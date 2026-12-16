/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * EqualizerController.kt is part of Auxio.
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

import android.content.Context
import android.media.audiofx.Equalizer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber as L

/** One adjustable band of the current audio output's equalizer. */
data class EqualizerBand(
    val index: Int,
    /** Center frequency in Hz. */
    val centerHz: Int,
    /** Current level in millibels. */
    val level: Int,
    val levelMin: Int,
    val levelMax: Int,
)

/** Everything the equalizer screen needs to render. */
data class EqualizerState(
    val attached: Boolean = false,
    val unsupported: Boolean = false,
    val enabled: Boolean = false,
    val presetIndex: Int? = null,
    val asmrPresetId: String? = null,
    val presetNames: List<String> = emptyList(),
    val bands: List<EqualizerBand> = emptyList(),
)

/**
 * Owns the [Equalizer] effect for the player's audio session.
 *
 * The effect is tied to the audio session the player renders into, so this has to be attached and
 * released together with the player, not with whichever screen happens to be open. Settings are
 * applied when attaching and persisted independently of the effect's lifetime, since closing the
 * service must not lose a user's tuning.
 */
@Singleton
class EqualizerController @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private var config = EqualizerConfig.decode(preferences.getString(KEY_CONFIG, null))
    private var equalizer: Equalizer? = null
    private var attachedSessionId = NO_SESSION

    private val _state = MutableStateFlow(EqualizerState())
    val state: StateFlow<EqualizerState> = _state.asStateFlow()

    /**
     * Bind to the given audio session, replacing any previous binding. Idempotent, so it is safe to
     * call whenever the player's session is (re)established.
     */
    @Synchronized
    fun attach(sessionId: Int) {
        if (sessionId <= 0) {
            L.w("Cannot attach the equalizer to audio session $sessionId")
            return
        }
        if (sessionId == attachedSessionId && equalizer != null) {
            return
        }

        detachInternal()
        attachedSessionId = sessionId

        val created =
            runCatching { Equalizer(0, sessionId) }
                .onFailure { L.e(it, "Equalizer is unavailable on this audio output") }
                .getOrNull()
        if (created == null || !apply(created)) {
            runCatching { created?.release() }
            equalizer = null
            attachedSessionId = NO_SESSION
            _state.value = EqualizerState(attached = true, unsupported = true)
            return
        }

        equalizer = created
        publish(created)
    }

    /** Release the effect. Settings stay persisted and are applied on the next attach. */
    @Synchronized
    fun release() {
        detachInternal()
        _state.value = EqualizerState()
    }

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (config.enabled == enabled) return
        config = config.copy(enabled = enabled)
        equalizer?.let { eq ->
            runCatching { eq.setEnabled(enabled) }
                .onFailure { L.e(it, "Unable to change the equalizer on/off state") }
        }
        persist()
        publish()
    }

    @Synchronized
    fun selectPreset(index: Int) {
        val eq = equalizer ?: return
        val presetCount = runCatching { eq.numberOfPresets.toInt() }.getOrDefault(0)
        if (index !in 0 until presetCount) return

        val applied =
            runCatching {
                    eq.usePreset(index.toShort())
                    true
                }
                .getOrDefault(false)
        if (!applied) {
            L.w("Equalizer preset $index was rejected by the audio output")
            return
        }

        // Choosing a preset is only audible with the effect switched on.
        runCatching { eq.setEnabled(true) }
        config =
            config.copy(
                enabled = true,
                presetIndex = index,
                asmrPresetId = null,
                levels = readBands(eq)?.associate { it.centerHz to it.level } ?: config.levels,
            )
        persist()
        publish(eq)
    }

    @Synchronized
    fun selectAsmrPreset(preset: AsmrEqualizerPreset) {
        val eq = equalizer ?: return
        val bands = readBands(eq) ?: return
        val newLevels = mutableMapOf<Int, Int>()
        bands.forEach { band ->
            val target = preset.levelForHz(band.centerHz).coerceIn(band.levelMin, band.levelMax)
            runCatching { eq.setBandLevel(band.index.toShort(), target.toShort()) }
                .onFailure { L.e(it, "Unable to apply ASMR preset band ${band.index}") }
            newLevels[band.centerHz] = target
        }
        runCatching { eq.setEnabled(true) }
        config =
            config.copy(
                enabled = true,
                presetIndex = null,
                asmrPresetId = preset.id,
                levels = newLevels,
            )
        persist()
        publish(eq)
    }

    /** Move a band by hand, which turns the current preset into a custom tuning. */
    @Synchronized
    fun setBandLevel(bandIndex: Int, level: Int) {
        val eq = equalizer ?: return
        val bands = readBands(eq) ?: return
        val band = bands.getOrNull(bandIndex) ?: return
        val clamped = level.coerceIn(band.levelMin, band.levelMax)

        runCatching { eq.setBandLevel(band.index.toShort(), clamped.toShort()) }
            .onFailure { L.e(it, "Unable to change equalizer band $bandIndex") }
        runCatching { eq.setEnabled(true) }

        config =
            config.copy(
                enabled = true,
                presetIndex = null,
                asmrPresetId = null,
                levels =
                    bands.associate {
                        it.centerHz to if (it.index == bandIndex) clamped else it.level
                    },
            )
        persist()
        publish(eq)
    }

    /** Flatten every band, keeping the effect switched on. */
    @Synchronized
    fun reset() {
        val eq = equalizer ?: return
        val bands = readBands(eq) ?: return

        bands.forEach { band -> runCatching { eq.setBandLevel(band.index.toShort(), 0) } }
        config =
            config.copy(
                presetIndex = null,
                asmrPresetId = null,
                levels = bands.associate { it.centerHz to 0 },
            )
        persist()
        publish(eq)
    }

    /** Applies the stored configuration to a fresh effect. */
    private fun apply(eq: Equalizer): Boolean =
        runCatching {
                val bands = readBands(eq) ?: return false
                val presetIndex = config.presetIndex
                if (
                    presetIndex != null &&
                        presetIndex < runCatching { eq.numberOfPresets.toInt() }.getOrDefault(0)
                ) {
                    eq.usePreset(presetIndex.toShort())
                } else {
                    val levels = config.levelsFor(bands.map { it.centerHz })
                    bands.forEachIndexed { index, band ->
                        eq.setBandLevel(
                            band.index.toShort(),
                            levels[index].coerceIn(band.levelMin, band.levelMax).toShort(),
                        )
                    }
                }
                runCatching { eq.setEnabled(config.enabled) }
                true
            }
            .getOrElse {
                L.e(it, "Unable to apply equalizer settings")
                false
            }

    private fun readBands(eq: Equalizer): List<EqualizerBand>? =
        runCatching {
                val count = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val min = range[0].toInt()
                val max = range[1].toInt()
                (0 until count).map { index ->
                    EqualizerBand(
                        index = index,
                        centerHz = eq.getCenterFreq(index.toShort()) / 1000,
                        level = eq.getBandLevel(index.toShort()).toInt(),
                        levelMin = min,
                        levelMax = max,
                    )
                }
            }
            .getOrElse {
                L.e(it, "Unable to read the equalizer's bands")
                null
            }

    private fun readPresetNames(eq: Equalizer): List<String> =
        runCatching {
                (0 until eq.numberOfPresets.toInt()).map { index ->
                    eq.getPresetName(index.toShort()).orEmpty()
                }
            }
            .getOrDefault(emptyList())

    private fun publish(eq: Equalizer? = equalizer) {
        if (eq == null) {
            _state.value = EqualizerState()
            return
        }

        val bands = readBands(eq)
        if (bands == null) {
            // Control was lost, e.g. the output was disconnected. Nothing more can be adjusted.
            detachInternal()
            _state.value = EqualizerState(attached = true, unsupported = true)
            return
        }

        _state.value =
            EqualizerState(
                attached = true,
                enabled = config.enabled,
                presetIndex = config.presetIndex,
                asmrPresetId = config.asmrPresetId,
                presetNames = readPresetNames(eq),
                bands = bands,
            )
    }

    private fun detachInternal() {
        runCatching { equalizer?.release() }
        equalizer = null
        attachedSessionId = NO_SESSION
    }

    private fun persist() {
        preferences.edit().putString(KEY_CONFIG, config.encode()).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "equalizer"
        const val KEY_CONFIG = "config"
        const val NO_SESSION = -1
    }
}

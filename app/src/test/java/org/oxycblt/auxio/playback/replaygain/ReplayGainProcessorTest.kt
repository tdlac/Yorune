/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * ReplayGainProcessorTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.replaygain

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import io.mockk.every
import io.mockk.mockk
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.state.PlaybackStateManager
import org.oxycblt.musikr.Album
import org.oxycblt.musikr.MusicParent
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.ReplayGainAdjustment

class ReplayGainProcessorTest {
    @Test
    fun `every mode has a unique integer code that round-trips`() {
        val codes =
            listOf(
                IntegerTable.REPLAY_GAIN_MODE_OFF,
                IntegerTable.REPLAY_GAIN_MODE_TRACK,
                IntegerTable.REPLAY_GAIN_MODE_ALBUM,
                IntegerTable.REPLAY_GAIN_MODE_DYNAMIC,
            )
        val modes = enumValues<ReplayGainMode>().toList()

        assertEquals(modes.size, codes.size)
        assertEquals(codes.size, codes.toSet().size)
        modes.forEachIndexed { index, mode ->
            assertEquals(mode, ReplayGainMode.fromIntCode(codes[index]))
        }
    }

    @Test
    fun `fromIntCode returns null for invalid codes`() {
        val invalid =
            listOf(
                Int.MIN_VALUE,
                -1,
                0,
                1,
                IntegerTable.REPLAY_GAIN_MODE_OFF - 1,
                IntegerTable.REPLAY_GAIN_MODE_DYNAMIC + 1,
            )

        invalid.forEach { code -> assertNull(ReplayGainMode.fromIntCode(code)) }
    }

    @Test
    fun `preAmp separates with-tag and without-tag dB values`() {
        val preAmp = ReplayGainPreAmp(with = -6f, without = 0f)

        assertEquals(-6f, preAmp.with, 0f)
        assertEquals(0f, preAmp.without, 0f)
        assertEquals(ReplayGainPreAmp(with = -6f, without = 0f), preAmp)
        assertEquals(ReplayGainPreAmp(with = -3f, without = 0f), preAmp.copy(with = -3f))
    }

    @Test
    fun `formatDb selects positive or negative resource and passes absolute value`() {
        val context =
            mockk<Context> {
                every { getString(any(), *anyVararg()) } answers
                    {
                        val value =
                            args
                                .drop(1)
                                .flatMap { if (it is Array<*>) it.toList() else listOf(it) }
                                .first()
                        when (firstArg<Int>()) {
                            R.string.fmt_db_pos -> "+$value dB"
                            R.string.fmt_db_neg -> "-$value dB"
                            else -> error("Unexpected string resource ${firstArg<Int>()}")
                        }
                    }
            }

        assertEquals("+0.0 dB", 0f.formatDb(context))
        assertEquals("+2.5 dB", 2.5f.formatDb(context))
        assertEquals("-2.5 dB", (-2.5f).formatDb(context))
    }

    @Test
    fun `track mode prefers track gain plus with pre-amp`() {
        val processor =
            makeProcessor(
                ReplayGainMode.TRACK,
                preAmp = ReplayGainPreAmp(with = -3f, without = 6f),
                trackGain = 6f,
                albumGain = -6f,
            )

        val out = processSamples(processor, shortArrayOf(10_000))
        assertSampleEquals(expectedSample(10_000, gainMultiplier(3f)), out[0])
    }

    @Test
    fun `track mode falls back to album gain when track gain is absent`() {
        val processor =
            makeProcessor(
                ReplayGainMode.TRACK,
                albumGain = -6f,
            )

        val out = processSamples(processor, shortArrayOf(20_000))
        assertSampleEquals(expectedSample(20_000, gainMultiplier(-6f)), out[0])
    }

    @Test
    fun `album mode prefers album gain plus with pre-amp`() {
        val processor =
            makeProcessor(
                ReplayGainMode.ALBUM,
                preAmp = ReplayGainPreAmp(with = 1f, without = 6f),
                trackGain = 6f,
                albumGain = -6f,
            )

        val out = processSamples(processor, shortArrayOf(20_000))
        assertSampleEquals(expectedSample(20_000, gainMultiplier(-5f)), out[0])
    }

    @Test
    fun `album mode falls back to track gain when album gain is absent`() {
        val processor =
            makeProcessor(
                ReplayGainMode.ALBUM,
                trackGain = -6f,
            )

        val out = processSamples(processor, shortArrayOf(20_000))
        assertSampleEquals(expectedSample(20_000, gainMultiplier(-6f)), out[0])
    }

    @Test
    fun `dynamic mode uses album gain when playing from the song album`() {
        val album = mockk<Album>(relaxed = true)
        val processor =
            makeProcessor(
                ReplayGainMode.DYNAMIC,
                trackGain = 6f,
                albumGain = -6f,
                playbackParent = album,
                songAlbum = album,
            )

        val out = processSamples(processor, shortArrayOf(20_000))
        assertSampleEquals(expectedSample(20_000, gainMultiplier(-6f)), out[0])
    }

    @Test
    fun `dynamic mode uses track gain when parent is absent or a different album`() {
        val songAlbum = mockk<Album>(relaxed = true)
        for (parent in listOf(null, mockk<Album>(relaxed = true))) {
            val processor =
                makeProcessor(
                    ReplayGainMode.DYNAMIC,
                    trackGain = 6f,
                    albumGain = -6f,
                    playbackParent = parent,
                    songAlbum = songAlbum,
                )

            val out = processSamples(processor, shortArrayOf(10_000))
            assertSampleEquals(expectedSample(10_000, gainMultiplier(6f)), out[0])
        }
    }

    @Test
    fun `missing tags fall back to without pre-amp in every enabled mode`() {
        val preAmp = ReplayGainPreAmp(with = 6f, without = -6f)
        for (mode in listOf(ReplayGainMode.TRACK, ReplayGainMode.ALBUM, ReplayGainMode.DYNAMIC)) {
            val album = mockk<Album>(relaxed = true)
            val processor =
                makeProcessor(
                    mode,
                    preAmp = preAmp,
                    playbackParent = album,
                    songAlbum = album,
                )

            val out = processSamples(processor, shortArrayOf(20_000))
            assertSampleEquals(expectedSample(20_000, gainMultiplier(-6f)), out[0])
        }
    }

    @Test
    fun `off mode ignores tags and applies without pre-amp`() {
        val processor =
            makeProcessor(
                ReplayGainMode.OFF,
                preAmp = ReplayGainPreAmp(with = 6f, without = -6f),
                trackGain = 6f,
                albumGain = 6f,
            )

        val out = processSamples(processor, shortArrayOf(20_000))
        assertSampleEquals(expectedSample(20_000, gainMultiplier(-6f)), out[0])
    }

    @Test
    fun `zero dB adjustment bypasses scaling and copies PCM bytes verbatim`() {
        val samples = shortArrayOf(0x1234, -0x2345, 0, Short.MAX_VALUE, Short.MIN_VALUE)
        val input = ByteBuffer.allocate(samples.size * 2)
        samples.forEach { sample ->
            input.put(sample.toByte())
            input.put(sample.toInt().shr(8).toByte())
        }
        input.flip()
        val expectedBytes = ByteArray(input.remaining()).also { input.duplicate().get(it) }

        val disabled =
            makeProcessor(
                ReplayGainMode.OFF,
                preAmp = ReplayGainPreAmp(0f, 0f),
                trackGain = 6f,
                albumGain = 6f,
            )
        disabled.queueInput(input)
        assertArrayEquals(expectedBytes, readAll(disabled.getOutput()))

        val neutralTrack =
            makeProcessor(
                ReplayGainMode.TRACK,
                trackGain = 0f,
                albumGain = -6f,
            )
        input.rewind()
        neutralTrack.queueInput(input)
        assertArrayEquals(expectedBytes, readAll(neutralTrack.getOutput()))
    }

    @Test
    fun `positive gain scales 16-bit PCM and clamps without integer wraparound`() {
        val processor = makeProcessor(ReplayGainMode.TRACK, trackGain = 6f)
        val multiplier = gainMultiplier(6f)

        val out =
            processSamples(
                processor,
                shortArrayOf(10_000, 25_000, -25_000, 0, -10_000),
            )

        assertSampleEquals(expectedSample(10_000, multiplier), out[0])
        assertEquals(Short.MAX_VALUE, out[1])
        assertEquals(Short.MIN_VALUE, out[2])
        assertEquals(0.toShort(), out[3])
        assertSampleEquals(expectedSample(-10_000, multiplier), out[4])
    }

    @Test
    fun `negative gain attenuates 16-bit PCM samples`() {
        val processor = makeProcessor(ReplayGainMode.ALBUM, albumGain = -6f)
        val multiplier = gainMultiplier(-6f)

        val out =
            processSamples(
                processor,
                shortArrayOf(20_000, -20_000, 0, Short.MAX_VALUE, Short.MIN_VALUE),
            )

        assertSampleEquals(expectedSample(20_000, multiplier), out[0])
        assertSampleEquals(expectedSample(-20_000, multiplier), out[1])
        assertEquals(0.toShort(), out[2])
        assertSampleEquals(expectedSample(Short.MAX_VALUE.toInt(), multiplier), out[3])
        assertSampleEquals(expectedSample(Short.MIN_VALUE.toInt(), multiplier), out[4])
    }

    @Test
    fun `configure accepts 16-bit PCM and rejects other encodings`() {
        val processor = makeProcessor(ReplayGainMode.OFF)
        val format16 = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)

        assertEquals(format16, processor.configure(format16))

        for (encoding in
            listOf(
                C.ENCODING_PCM_8BIT,
                C.ENCODING_PCM_24BIT,
                C.ENCODING_PCM_32BIT,
                C.ENCODING_PCM_FLOAT,
            )) {
            val unsupported = AudioProcessor.AudioFormat(44100, 2, encoding)
            assertThrows(AudioProcessor.UnhandledAudioFormatException::class.java) {
                processor.configure(unsupported)
            }
        }
    }

    private fun makeProcessor(
        mode: ReplayGainMode,
        preAmp: ReplayGainPreAmp = ReplayGainPreAmp(0f, 0f),
        trackGain: Float? = null,
        albumGain: Float? = null,
        playbackParent: MusicParent? = null,
        songAlbum: Album? = null,
    ): ReplayGainAudioProcessor {
        val album = songAlbum ?: mockk(relaxed = true)
        val song =
            mockk<Song> {
                every { replayGainAdjustment } returns ReplayGainAdjustment(trackGain, albumGain)
                every { this@mockk.album } returns album
            }
        val playbackManager =
            mockk<PlaybackStateManager> {
                every { currentSong } returns song
                every { parent } returns playbackParent
            }
        val settings =
            mockk<PlaybackSettings> {
                every { replayGainMode } returns mode
                every { replayGainPreAmp } returns preAmp
            }
        return ReplayGainAudioProcessor(playbackManager, settings).also {
            it.onReplayGainSettingsChanged()
        }
    }

    private fun processSamples(
        processor: ReplayGainAudioProcessor,
        samples: ShortArray,
    ): ShortArray {
        val input = ByteBuffer.allocate(samples.size * 2)
        samples.forEach { sample ->
            input.put(sample.toByte())
            input.put(sample.toInt().shr(8).toByte())
        }
        input.flip()
        processor.queueInput(input)
        assertEquals(input.limit(), input.position())

        val output = processor.getOutput()
        assertEquals(samples.size * 2, output.remaining())
        return ShortArray(samples.size) {
            val low = output.get().toInt().and(0xFF)
            val high = output.get().toInt().shl(8)
            (low or high).toShort()
        }
    }

    private fun readAll(buffer: ByteBuffer): ByteArray =
        ByteArray(buffer.remaining()).also { buffer.get(it) }

    private fun gainMultiplier(db: Float): Double = 10.0.pow(db.toDouble() / 20.0)

    private fun expectedSample(sample: Int, multiplier: Double): Int =
        (sample * multiplier).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())

    private fun assertSampleEquals(expected: Int, actual: Short, tolerance: Int = 2) {
        assertTrue(
            "Expected $expected ±$tolerance but was $actual",
            abs(actual.toInt() - expected) <= tolerance,
        )
    }
}

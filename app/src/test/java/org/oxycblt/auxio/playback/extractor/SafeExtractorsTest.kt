/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SafeExtractorsTest.kt is part of Auxio.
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
 
package org.oxycblt.auxio.playback.extractor

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class SafeExtractorsTest {

    private class ByteArrayDataReader(private val data: ByteArray) : DataReader {
        private val stream = ByteArrayInputStream(data)

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val bytesRead = stream.read(buffer, offset, length)
            return if (bytesRead == -1) C.RESULT_END_OF_INPUT else bytesRead
        }
    }

    private fun createExtractorInput(data: ByteArray): DefaultExtractorInput {
        return DefaultExtractorInput(ByteArrayDataReader(data), 0, data.size.toLong())
    }

    @Test
    fun testUdtaMaskingExtractorInput_masksUdtaToFree() {
        // Construct standard 8-byte atom header for 'udta'
        // Length = 12 (0x00, 0x00, 0x00, 0x0C), Type = 'udta' (0x75, 0x64, 0x74, 0x61), Payload = 4
        // arbitrary bytes
        val data =
            byteArrayOf(
                0x00,
                0x00,
                0x00,
                0x0C,
                'u'.code.toByte(),
                'd'.code.toByte(),
                't'.code.toByte(),
                'a'.code.toByte(),
                0x01,
                0x02,
                0x03,
                0x04,
            )

        val rawInput = createExtractorInput(data)
        val maskingInput = UdtaMaskingExtractorInput(rawInput)

        val readBuffer = ByteArray(8)
        val success = maskingInput.readFully(readBuffer, 0, 8, true)
        assertTrue(success)

        val expectedHeader =
            byteArrayOf(
                0x00,
                0x00,
                0x00,
                0x0C,
                'f'.code.toByte(),
                'r'.code.toByte(),
                'e'.code.toByte(),
                'e'.code.toByte(),
            )
        assertArrayEquals(expectedHeader, readBuffer)
    }

    @Test
    fun testUdtaMaskingExtractorInput_keepsOtherAtomsUnchanged() {
        // 'moov' atom header
        val data =
            byteArrayOf(
                0x00,
                0x00,
                0x00,
                0x20,
                'm'.code.toByte(),
                'o'.code.toByte(),
                'o'.code.toByte(),
                'v'.code.toByte(),
            )

        val rawInput = createExtractorInput(data)
        val maskingInput = UdtaMaskingExtractorInput(rawInput)

        val readBuffer = ByteArray(8)
        maskingInput.readFully(readBuffer, 0, 8)

        val expectedHeader =
            byteArrayOf(
                0x00,
                0x00,
                0x00,
                0x20,
                'm'.code.toByte(),
                'o'.code.toByte(),
                'o'.code.toByte(),
                'v'.code.toByte(),
            )
        assertArrayEquals(expectedHeader, readBuffer)
    }

    @Test
    fun testSafeExtractorsFactory_wrapsMp4Extractor() {
        val dummyFactory = ExtractorsFactory { arrayOf(Mp4Extractor(), SafeMp4Extractor()) }
        val factory = SafeExtractorsFactory(dummyFactory)
        val extractors = factory.createExtractors()

        var safeMp4Count = 0
        var rawMp4Count = 0

        for (extractor in extractors) {
            if (extractor is SafeMp4Extractor) {
                safeMp4Count++
                assertTrue(extractor.underlyingImplementation is Mp4Extractor)
            } else if (extractor is Mp4Extractor) {
                rawMp4Count++
            }
        }

        assertEquals(2, safeMp4Count)
        assertEquals(0, rawMp4Count)
    }

    @Test
    fun testSafeMp4Extractor_delegation() {
        val dummyOutput =
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput {
                    return object : TrackOutput {
                        override fun format(format: androidx.media3.common.Format) {}

                        override fun sampleData(
                            input: DataReader,
                            length: Int,
                            allowEndOfInput: Boolean,
                            sampleDataPart: Int,
                        ): Int = length

                        override fun sampleData(
                            data: androidx.media3.common.util.ParsableByteArray,
                            length: Int,
                            sampleDataPart: Int,
                        ) {}

                        override fun sampleMetadata(
                            timeUs: Long,
                            flags: Int,
                            size: Int,
                            offset: Int,
                            cryptoData: TrackOutput.CryptoData?,
                        ) {}
                    }
                }

                override fun endTracks() {}

                override fun seekMap(seekMap: SeekMap) {}
            }

        val safeExtractor = SafeMp4Extractor()
        safeExtractor.init(dummyOutput)
        safeExtractor.seek(0, 0)
        safeExtractor.release()
    }
}

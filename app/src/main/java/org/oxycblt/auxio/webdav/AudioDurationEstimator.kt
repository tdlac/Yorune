/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioDurationEstimator.kt is part of Auxio.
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

import java.nio.charset.StandardCharsets

internal object AudioDurationEstimator {
    private const val MAX_PLAUSIBLE_MP3_MS = 24L * 3600 * 1000 // 有声书/长音声远超 3 小时，放宽到 24 小时

    private fun readBe32(b: ByteArray, pos: Int): Int {
        if (pos + 4 > b.size) return 0
        return ((b[pos].toInt() and 0xFF) shl 24) or
            ((b[pos + 1].toInt() and 0xFF) shl 16) or
            ((b[pos + 2].toInt() and 0xFF) shl 8) or
            (b[pos + 3].toInt() and 0xFF)
    }

    internal fun estimateMp3Duration(
        bytes: ByteArray,
        tagEnd: Int,
        fileSize: Long,
        audioHead: ByteArray? = null,
    ): Long {
        if (fileSize <= 0L) return 0L
        val audioSize = (fileSize - tagEnd).coerceAtLeast(0L)
        if (audioSize <= 0L) return 0L

        val (scanBytes, startOffset) =
            if (audioHead != null && audioHead.isNotEmpty()) {
                Pair(audioHead, 0)
            } else {
                Pair(bytes, tagEnd)
            }

        var offset = startOffset
        val maxOffset = minOf(scanBytes.size - 4, startOffset + 32768)
        while (offset <= maxOffset) {
            if (
                (scanBytes[offset].toInt() and 0xFF) == 0xFF &&
                    (scanBytes[offset + 1].toInt() and 0xE0) == 0xE0
            ) {
                val b1 = scanBytes[offset + 1].toInt() and 0xFF
                val b2 = scanBytes[offset + 2].toInt() and 0xFF
                val b3 = scanBytes[offset + 3].toInt() and 0xFF

                val mpegVersion = (b1 ushr 3) and 3
                val layer = (b1 ushr 1) and 3
                if (mpegVersion != 1 && layer != 0) {
                    val bitrateIndex = (b2 ushr 4) and 0x0F
                    val samplingRateIndex = (b2 ushr 2) and 0x03
                    val channelMode = (b3 ushr 6) and 0x03

                    val sampleRate =
                        when (mpegVersion) {
                            3 ->
                                intArrayOf(44100, 48000, 32000, 0).getOrElse(samplingRateIndex) {
                                    0
                                }
                            2 ->
                                intArrayOf(22050, 24000, 16000, 0).getOrElse(samplingRateIndex) {
                                    0
                                }
                            0 ->
                                intArrayOf(11025, 12000, 8000, 0).getOrElse(samplingRateIndex) { 0 }
                            else -> 0
                        }

                    if (sampleRate > 0 && bitrateIndex in 1..14) {
                        val samplesPerFrame =
                            when {
                                layer == 3 -> 384
                                layer == 2 -> 1152
                                mpegVersion == 3 -> 1152
                                else -> 576
                            }

                        // Xing / Info 探测
                        val xingOffsets =
                            when {
                                mpegVersion == 3 ->
                                    if (channelMode == 3) intArrayOf(offset + 21, offset + 17)
                                    else intArrayOf(offset + 36, offset + 32)
                                else ->
                                    if (channelMode == 3) intArrayOf(offset + 13)
                                    else intArrayOf(offset + 21)
                            }

                        for (xo in xingOffsets) {
                            if (xo + 8 <= scanBytes.size) {
                                val tag = String(scanBytes, xo, 4, StandardCharsets.ISO_8859_1)
                                if (tag == "Xing" || tag == "Info") {
                                    val flags = readBe32(scanBytes, xo + 4)
                                    if ((flags and 0x01) != 0 && xo + 12 <= scanBytes.size) {
                                        val frames =
                                            (readBe32(scanBytes, xo + 8).toLong() and 0xFFFFFFFFL)
                                        if (frames > 0L) {
                                            val dur =
                                                (frames * samplesPerFrame * 1000L) / sampleRate
                                            if (dur in 1000L..MAX_PLAUSIBLE_MP3_MS) {
                                                return dur
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // VBRI 探测
                        val vbriOffset = offset + 36
                        if (vbriOffset + 18 <= scanBytes.size) {
                            val tag = String(scanBytes, vbriOffset, 4, StandardCharsets.ISO_8859_1)
                            if (tag == "VBRI") {
                                val frames =
                                    (readBe32(scanBytes, vbriOffset + 14).toLong() and 0xFFFFFFFFL)
                                if (frames > 0L) {
                                    val dur = (frames * samplesPerFrame * 1000L) / sampleRate
                                    if (dur in 1000L..MAX_PLAUSIBLE_MP3_MS) {
                                        return dur
                                    }
                                }
                            }
                        }

                        // CBR 兜底
                        val kbps =
                            if (mpegVersion == 3 && layer == 1) {
                                intArrayOf(
                                    0,
                                    32,
                                    40,
                                    48,
                                    56,
                                    64,
                                    80,
                                    96,
                                    112,
                                    128,
                                    160,
                                    192,
                                    224,
                                    256,
                                    320,
                                )[bitrateIndex]
                            } else if (mpegVersion == 3 && layer == 2) {
                                intArrayOf(
                                    0,
                                    32,
                                    48,
                                    56,
                                    64,
                                    80,
                                    96,
                                    112,
                                    128,
                                    160,
                                    192,
                                    224,
                                    256,
                                    320,
                                    384,
                                )[bitrateIndex]
                            } else {
                                intArrayOf(
                                    0,
                                    8,
                                    16,
                                    24,
                                    32,
                                    40,
                                    48,
                                    56,
                                    64,
                                    80,
                                    96,
                                    112,
                                    128,
                                    144,
                                    160,
                                )[bitrateIndex]
                            }

                        if (kbps > 0) {
                            val dur = (audioSize * 8L * 1000L) / (kbps * 1000L)
                            if (dur in 1000L..MAX_PLAUSIBLE_MP3_MS) {
                                return dur
                            }
                        }
                    }
                }
            }
            offset++
        }
        return 0L
    }

    /** STREAMINFO 里总采样数为 0 时从文件尾的最后一个帧头推算总采样数。 帧头用 CRC-8 校验，避免把音频数据里的伪同步字当成帧。 */
    internal fun estimateFlacDurationFromTail(tail: ByteArray, sampleRateHz: Int): Long {
        if (sampleRateHz <= 0 || tail.size < 16) return 0L
        val maxPlausibleSamples = sampleRateHz.toLong() * 24L * 3600L
        var bestSamples = 0L
        var i = 0
        while (i + 16 <= tail.size) {
            if ((tail[i].toInt() and 0xFF) == 0xFF && (tail[i + 1].toInt() and 0xFE) == 0xF8) {
                val blockSizeCode = (tail[i + 2].toInt() and 0xF0) ushr 4
                val sampleRateCode = tail[i + 2].toInt() and 0x0F
                val decoded = decodeFlacUtf8Number(tail, i + 4)
                if (blockSizeCode != 0 && sampleRateCode != 15 && decoded != null) {
                    val numberOffset = i + 4
                    val (number, numberLength) = decoded
                    var extraOffset = numberOffset + numberLength
                    val (blockSize, blockExtra) = flacBlockSize(blockSizeCode, tail, extraOffset)
                    extraOffset += blockExtra
                    val sampleRateExtra =
                        when (sampleRateCode) {
                            12 -> 1
                            13,
                            14 -> 2
                            else -> 0
                        }
                    val headerLength = 4 + numberLength + blockExtra + sampleRateExtra
                    if (
                        blockSize > 0 &&
                            i + headerLength < tail.size &&
                            flacCrc8(tail, i, headerLength) ==
                                (tail[i + headerLength].toInt() and 0xFF)
                    ) {
                        val fixedBlocking = (tail[i + 1].toInt() and 0x01) == 0
                        val totalSamples =
                            if (fixedBlocking) {
                                (number + 1L) * blockSize
                            } else {
                                number + blockSize
                            }
                        if (totalSamples in 1L..maxPlausibleSamples) {
                            bestSamples = maxOf(bestSamples, totalSamples)
                        }
                        i += headerLength
                        continue
                    }
                }
            }
            i++
        }
        return if (bestSamples > 0L) (bestSamples * 1000L) / sampleRateHz else 0L
    }

    internal fun flacBlockSize(code: Int, bytes: ByteArray, extraOffset: Int): Pair<Long, Int> =
        when (code) {
            1 -> 192L to 0
            in 2..5 -> (576L shl (code - 2)) to 0
            6 ->
                if (extraOffset < bytes.size) ((bytes[extraOffset].toLong() and 0xFF) + 1L) to 1
                else 0L to 0
            7 ->
                if (extraOffset + 2 <= bytes.size) {
                    (((bytes[extraOffset].toLong() and 0xFF) shl 8) or
                        (bytes[extraOffset + 1].toLong() and 0xFF)) + 1L to 2
                } else 0L to 0
            in 8..15 -> (256L shl (code - 8)) to 0
            else -> 0L to 0
        }

    internal fun flacCrc8(bytes: ByteArray, start: Int, length: Int): Int {
        var crc = 0
        for (k in start until start + length) {
            crc = crc xor (bytes[k].toInt() and 0xFF)
            repeat(8) {
                crc =
                    if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF
                    else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    internal fun decodeFlacUtf8Number(bytes: ByteArray, start: Int): Pair<Long, Int>? {
        if (start >= bytes.size) return null
        val first = bytes[start].toInt() and 0xFF
        val length: Int
        var value: Long
        when {
            first < 0x80 -> return first.toLong() to 1
            first and 0xE0 == 0xC0 -> {
                length = 2
                value = (first and 0x1F).toLong()
            }
            first and 0xF0 == 0xE0 -> {
                length = 3
                value = (first and 0x0F).toLong()
            }
            first and 0xF8 == 0xF0 -> {
                length = 4
                value = (first and 0x07).toLong()
            }
            first and 0xFC == 0xF8 -> {
                length = 5
                value = (first and 0x03).toLong()
            }
            first and 0xFE == 0xFC -> {
                length = 6
                value = (first and 0x01).toLong()
            }
            first == 0xFE -> {
                length = 7
                value = 0L
            }
            else -> return null
        }
        if (start + length > bytes.size) return null
        for (k in 1 until length) {
            val b = bytes[start + k].toInt() and 0xFF
            if (b and 0xC0 != 0x80) return null
            value = (value shl 6) or (b and 0x3F).toLong()
        }
        return value to length
    }

    internal fun parseTimeStringToMs(timeStr: String): Long {
        return try {
            val trimmed = timeStr.trim()
            if (trimmed.contains(':')) {
                val parts = trimmed.split(':')
                var totalSeconds = 0.0
                for (part in parts) {
                    totalSeconds = totalSeconds * 60.0 + part.toDouble()
                }
                (totalSeconds * 1000).toLong()
            } else {
                val secOrMs = trimmed.toDouble()
                if (secOrMs > 10000) secOrMs.toLong() else (secOrMs * 1000).toLong()
            }
        } catch (_: Exception) {
            0L
        }
    }
}

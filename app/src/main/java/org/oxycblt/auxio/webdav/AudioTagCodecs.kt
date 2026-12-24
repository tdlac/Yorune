/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * AudioTagCodecs.kt is part of Auxio.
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

internal data class MoovAtomInfo(
    val contentOffset: Int,
    val clampedLength: Int,
    val declaredSize: Long,
    val atomOffset: Int,
)

internal object AudioTagCodecs {
    private val MOOV_CHILD_TYPES = setOf("mvhd", "trak", "udta", "iods", "meta", "mvex", "free")

    internal fun id3v2Size(bytes: ByteArray): Int {
        if (bytes.size < 10) return 0
        if (
            bytes[0] != 'I'.code.toByte() ||
                bytes[1] != 'D'.code.toByte() ||
                bytes[2] != '3'.code.toByte()
        )
            return 0
        val synchsafe =
            ((bytes[6].toInt() and 0x7F) shl 21) or
                ((bytes[7].toInt() and 0x7F) shl 14) or
                ((bytes[8].toInt() and 0x7F) shl 7) or
                (bytes[9].toInt() and 0x7F)
        return synchsafe + 10
    }

    internal fun parseId3v2(bytes: ByteArray): Map<String, String> {
        val tags = mutableMapOf<String, String>()
        val version = bytes[3].toInt()
        var offset = 10
        val isSyncsafe = version >= 4

        while (offset + 10 <= bytes.size) {
            val frameId =
                String(bytes, offset, if (version == 2) 3 else 4, StandardCharsets.ISO_8859_1)
            if (frameId.all { it == '\u0000' } || !frameId.all { it.isLetterOrDigit() }) break

            val headerSize = if (version == 2) 6 else 10
            val frameSize =
                if (version == 2) {
                    ((bytes[offset + 3].toInt() and 0xFF) shl 16) or
                        ((bytes[offset + 4].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 5].toInt() and 0xFF)
                } else if (isSyncsafe) {
                    ((bytes[offset + 4].toInt() and 0x7F) shl 21) or
                        ((bytes[offset + 5].toInt() and 0x7F) shl 14) or
                        ((bytes[offset + 6].toInt() and 0x7F) shl 7) or
                        (bytes[offset + 7].toInt() and 0x7F)
                } else {
                    ((bytes[offset + 4].toInt() and 0xFF) shl 24) or
                        ((bytes[offset + 5].toInt() and 0xFF) shl 16) or
                        ((bytes[offset + 6].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 7].toInt() and 0xFF)
                }

            offset += headerSize
            if (frameSize <= 0 || offset + frameSize > bytes.size) break

            if (frameId.startsWith("T")) {
                val enc = bytes[offset].toInt()
                val charset =
                    when (enc) {
                        1 -> StandardCharsets.UTF_16
                        2 -> StandardCharsets.UTF_16BE
                        3 -> StandardCharsets.UTF_8
                        else -> StandardCharsets.ISO_8859_1
                    }
                val rawText =
                    String(bytes, offset + 1, frameSize - 1, charset).trim {
                        it <= ' ' || it == '\u0000'
                    }
                if (rawText.isNotEmpty()) {
                    // 多个 TPE1 帧表示多位艺术家，直接覆盖会只剩最后一位
                    if (frameId == "TPE1" || frameId == "TP1") {
                        appendArtist(tags, frameId, rawText)
                    } else {
                        tags[frameId] = rawText
                    }
                }
            } else if (frameId == "USLT" || frameId == "ULT") {
                val parsed = parseUsltFrame(bytes, offset, frameSize)
                if (!parsed.isNullOrBlank()) {
                    tags["USLT"] = parsed
                }
            } else if (frameId == "COMM" || frameId == "COM") {
                val parsed = parseUsltFrame(bytes, offset, frameSize)
                if (!parsed.isNullOrBlank()) {
                    tags["COMM"] = parsed
                }
            }
            offset += frameSize
        }
        return tags
    }

    internal fun parseUsltFrame(bytes: ByteArray, offset: Int, frameSize: Int): String? {
        if (frameSize < 5) return null
        val enc = bytes[offset].toInt()
        val charset =
            when (enc) {
                1 -> StandardCharsets.UTF_16
                2 -> StandardCharsets.UTF_16BE
                3 -> StandardCharsets.UTF_8
                else -> StandardCharsets.ISO_8859_1
            }
        var p = offset + 4 // skip enc(1) + lang(3)
        val end = offset + frameSize
        val isUtf16 = (enc == 1 || enc == 2)
        while (p < end) {
            if (isUtf16) {
                if (p + 1 < end && bytes[p] == 0.toByte() && bytes[p + 1] == 0.toByte()) {
                    p += 2
                    break
                }
                p += 2
            } else {
                if (bytes[p] == 0.toByte()) {
                    p += 1
                    break
                }
                p += 1
            }
        }
        if (p >= end) return null
        return runCatching {
                String(bytes, p, end - p, charset).trim { it <= ' ' || it == '\u0000' }
            }
            .getOrNull()
    }

    internal fun parseFlacCommentsAt(bytes: ByteArray, flacStart: Int): Map<String, String> {
        val tags = mutableMapOf<String, String>()
        var offset = flacStart + 4
        while (offset + 4 <= bytes.size) {
            val blockHeader = bytes[offset].toInt()
            val isLast = (blockHeader and 0x80) != 0
            val blockType = blockHeader and 0x7F
            val length =
                ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
                    (bytes[offset + 3].toInt() and 0xFF)
            offset += 4

            if (blockType == 4 && offset + length <= bytes.size) {
                var p = offset
                val vendorLen = readLe32(bytes, p)
                p += 4 + vendorLen
                if (p + 4 <= offset + length) {
                    val count = readLe32(bytes, p)
                    p += 4
                    val maxComments = if (count in 1..100) count else if (count > 100) 100 else 0
                    for (i in 0 until maxComments) {
                        if (p + 4 > offset + length) break
                        val commentLen = readLe32(bytes, p)
                        p += 4
                        if (p + commentLen > offset + length) break
                        val comment = String(bytes, p, commentLen, StandardCharsets.UTF_8)
                        p += commentLen
                        val sep = comment.indexOf('=')
                        if (sep > 0) {
                            val key = comment.substring(0, sep).uppercase()
                            val value = comment.substring(sep + 1)
                            // Vorbis 注释允许重复键，重复 ARTIST 表示多位声优
                            if (key == "ARTIST") {
                                appendArtist(tags, key, value)
                            } else {
                                tags[key] = value
                            }
                        }
                    }
                }
                break
            }
            offset += length
            if (isLast) break
        }
        return tags
    }

    internal fun appendArtist(tags: MutableMap<String, String>, key: String, value: String) {
        if (value.isEmpty()) return
        val existing = tags[key]
        tags[key] = if (existing.isNullOrEmpty()) value else "$existing / $value"
    }

    internal fun readLe32(b: ByteArray, pos: Int): Int {
        if (pos + 4 > b.size) return 0
        return (b[pos].toInt() and 0xFF) or
            ((b[pos + 1].toInt() and 0xFF) shl 8) or
            ((b[pos + 2].toInt() and 0xFF) shl 16) or
            ((b[pos + 3].toInt() and 0xFF) shl 24)
    }

    internal fun readBe32(b: ByteArray, pos: Int): Int {
        if (pos + 4 > b.size) return 0
        return ((b[pos].toInt() and 0xFF) shl 24) or
            ((b[pos + 1].toInt() and 0xFF) shl 16) or
            ((b[pos + 2].toInt() and 0xFF) shl 8) or
            (b[pos + 3].toInt() and 0xFF)
    }

    internal fun readBe64(b: ByteArray, pos: Int): Long {
        if (pos + 8 > b.size) return 0L
        return ((b[pos].toLong() and 0xFF) shl 56) or
            ((b[pos + 1].toLong() and 0xFF) shl 48) or
            ((b[pos + 2].toLong() and 0xFF) shl 40) or
            ((b[pos + 3].toLong() and 0xFF) shl 32) or
            ((b[pos + 4].toLong() and 0xFF) shl 24) or
            ((b[pos + 5].toLong() and 0xFF) shl 16) or
            ((b[pos + 6].toLong() and 0xFF) shl 8) or
            (b[pos + 7].toLong() and 0xFF)
    }

    internal fun indexOf(src: ByteArray, target: ByteArray): Int {
        for (i in 0..src.size - target.size) {
            var match = true
            for (j in target.indices) {
                if (src[i + j] != target[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }

    internal fun parseFlacDurationAt(bytes: ByteArray, offset: Int): Long {
        if (bytes.size < offset + 42) return 0L
        val sampleRate =
            ((bytes[offset + 18].toInt() and 0xFF) shl 12) or
                ((bytes[offset + 19].toInt() and 0xFF) shl 4) or
                ((bytes[offset + 20].toInt() and 0xF0) ushr 4)
        val totalSamples =
            ((bytes[offset + 21].toLong() and 0x0F) shl 32) or
                ((bytes[offset + 22].toLong() and 0xFF) shl 24) or
                ((bytes[offset + 23].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 24].toLong() and 0xFF) shl 8) or
                (bytes[offset + 25].toLong() and 0xFF)

        return if (sampleRate > 0 && totalSamples > 0) {
            (totalSamples * 1000L) / sampleRate
        } else 0L
    }

    internal fun parseFlacSampleRateAt(bytes: ByteArray, offset: Int): Int {
        if (bytes.size < offset + 42) return 44100
        val sampleRate =
            ((bytes[offset + 18].toInt() and 0xFF) shl 12) or
                ((bytes[offset + 19].toInt() and 0xFF) shl 4) or
                ((bytes[offset + 20].toInt() and 0xF0) ushr 4)
        return if (sampleRate > 0) sampleRate else 44100
    }

    internal fun isFlacContainer(bytes: ByteArray): Boolean {
        if (
            bytes.size >= 4 &&
                bytes[0] == 'f'.code.toByte() &&
                bytes[1] == 'L'.code.toByte() &&
                bytes[2] == 'a'.code.toByte() &&
                (bytes[3] == 'C'.code.toByte() || bytes[3] == 'c'.code.toByte())
        ) {
            return true
        }
        if (
            bytes.size >= 10 &&
                bytes[0] == 'I'.code.toByte() &&
                bytes[1] == 'D'.code.toByte() &&
                bytes[2] == '3'.code.toByte()
        ) {
            val tagSize = id3v2Size(bytes)
            if (tagSize > 0 && tagSize + 4 <= bytes.size) {
                return bytes[tagSize] == 'f'.code.toByte() &&
                    bytes[tagSize + 1] == 'L'.code.toByte() &&
                    bytes[tagSize + 2] == 'a'.code.toByte()
            }
        }
        return false
    }

    internal fun isMp4ContainerAt(bytes: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 8 > bytes.size) return false
        val brand = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
        return brand == "ftyp" || brand == "moov"
    }

    internal data class Mp4Metadata(
        var title: String? = null,
        var artist: String? = null,
        var album: String? = null,
        var albumArtist: String? = null,
        var genre: String? = null,
        var lyrics: String? = null,
        var year: String? = null,
        var comment: String? = null,
        var description: String? = null,
        var trackNo: Int = 0,
        var trackTotal: Int = 0,
        var discNo: Int = 0,
        var discTotal: Int = 0,
        var durationMs: Long = 0L,
    )

    internal fun findMoovAtom(bytes: ByteArray, startOffset: Int = 0): MoovAtomInfo? {
        var offset = startOffset.coerceAtLeast(0)
        while (offset + 8 <= bytes.size) {
            val atomSize = readBe32(bytes, offset)
            val atomType = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            val (headerSize, effectiveSize) =
                when {
                    atomSize == 1 -> {
                        if (offset + 16 > bytes.size) break
                        Pair(16, readBe64(bytes, offset + 8))
                    }
                    atomSize == 0 -> {
                        Pair(8, (bytes.size - offset).toLong())
                    }
                    else -> {
                        Pair(8, (atomSize.toLong() and 0xFFFFFFFFL))
                    }
                }

            if (effectiveSize < headerSize) break

            if (atomType == "moov") {
                val available = (bytes.size - (offset + headerSize)).coerceAtLeast(0)
                val clampedLength =
                    (effectiveSize - headerSize).coerceAtMost(available.toLong()).toInt()
                return MoovAtomInfo(
                    contentOffset = offset + headerSize,
                    clampedLength = clampedLength,
                    declaredSize = effectiveSize,
                    atomOffset = offset,
                )
            }

            if (offset + effectiveSize > bytes.size) break
            offset += effectiveSize.toInt()
        }
        return null
    }

    /** head 里最后一个越界 atom 的结束偏移，也就是下一个顶层 atom 的起点。 典型布局 ftyp + (free) + mdat + moov 里可以直接得到 moov 的偏移。 */
    internal fun nextTopLevelAtomOffset(
        bytes: ByteArray,
        fileSize: Long,
        startOffset: Int = 0,
    ): Long {
        var offset = startOffset.toLong().coerceIn(0L, bytes.size.toLong())
        while (offset + 8L <= bytes.size.toLong()) {
            val o = offset.toInt()
            val sizeField = readBe32(bytes, o).toLong() and 0xFFFFFFFFL
            val headerSize = if (sizeField == 1L) 16L else 8L
            val effective =
                when {
                    sizeField == 1L -> {
                        if (o + 16 <= bytes.size) readBe64(bytes, o + 8) else return -1L
                    }
                    sizeField == 0L -> fileSize - offset
                    else -> sizeField
                }
            if (effective < headerSize) return -1L
            val end = offset + effective
            if (end > bytes.size.toLong()) {
                return if (end < fileSize) end else -1L
            }
            offset = end
        }
        return -1L
    }

    /**
     * 在任意偏移处按签名查找 moov atom，用于从 mdat 中间开始的尾部缓冲。 [endsAtBufferEnd] 为 true 表示缓冲就是文件尾，此时允许 moov
     * 恰好结束在缓冲末尾。
     */
    internal fun findMoovAtomAnywhere(bytes: ByteArray, endsAtBufferEnd: Boolean): MoovAtomInfo? {
        var i = 4
        while (i + 8 <= bytes.size) {
            if (
                bytes[i] == 'm'.code.toByte() &&
                    bytes[i + 1] == 'o'.code.toByte() &&
                    bytes[i + 2] == 'o'.code.toByte() &&
                    bytes[i + 3] == 'v'.code.toByte()
            ) {
                val atomOffset = i - 4
                var headerSize = 8
                var declared = readBe32(bytes, atomOffset).toLong() and 0xFFFFFFFFL
                if (declared == 1L) {
                    headerSize = 16
                    declared = if (i + 12 <= bytes.size) readBe64(bytes, i + 4) else 0L
                }
                if (declared >= headerSize) {
                    val contentOffset = i + 4
                    val contentAvailable = bytes.size - contentOffset
                    val atomEnd = atomOffset.toLong() + declared
                    val fits = atomEnd <= bytes.size.toLong()
                    val endsAtEnd = endsAtBufferEnd && atomEnd == bytes.size.toLong()
                    if (contentAvailable > 0 && (fits || endsAtEnd)) {
                        val clampedLength =
                            (declared - headerSize).coerceAtMost(contentAvailable.toLong()).toInt()
                        if (isPlausibleMoovContent(bytes, contentOffset, clampedLength)) {
                            return MoovAtomInfo(
                                contentOffset = contentOffset,
                                clampedLength = clampedLength,
                                declaredSize = declared,
                                atomOffset = atomOffset,
                            )
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    internal fun isPlausibleMoovContent(bytes: ByteArray, start: Int, length: Int): Boolean {
        if (length < 8 || start + 8 > bytes.size) return false
        val childSize = readBe32(bytes, start).toLong() and 0xFFFFFFFFL
        if (childSize < 8L || childSize > length.toLong()) return false
        val childType = String(bytes, start + 4, 4, StandardCharsets.ISO_8859_1)
        return childType in MOOV_CHILD_TYPES
    }

    internal fun parseMp4(
        bytes: ByteArray,
        baseOffset: Int = 0,
        tail: ByteArray? = null,
        moov: ByteArray? = null,
    ): Mp4Metadata {
        val meta = Mp4Metadata()
        if (moov != null && moov.isNotEmpty()) {
            if (moov.size >= 8 && String(moov, 4, 4, StandardCharsets.ISO_8859_1) == "moov") {
                parseMoovAtom(moov, 8, moov.size - 8, meta)
            } else {
                val found =
                    findMoovAtom(moov) ?: findMoovAtomAnywhere(moov, endsAtBufferEnd = false)
                if (found != null) {
                    parseMoovAtom(moov, found.contentOffset, found.clampedLength, meta)
                } else {
                    parseMoovAtom(moov, 0, moov.size, meta)
                }
            }
            return meta
        }

        val moovInHead = findMoovAtom(bytes, baseOffset)
        if (moovInHead != null) {
            parseMoovAtom(bytes, moovInHead.contentOffset, moovInHead.clampedLength, meta)
        } else if (tail != null && tail.isNotEmpty()) {
            // 真实尾部缓冲从 mdat 中间开始，顶层 atom 遍历第一步就会撞到垃圾长度；
            // 这里直接按 "moov" 签名扫描，并要求 atom 内容像 moov。
            val moovInTail =
                findMoovAtom(tail) ?: findMoovAtomAnywhere(tail, endsAtBufferEnd = true)
            if (moovInTail != null) {
                parseMoovAtom(tail, moovInTail.contentOffset, moovInTail.clampedLength, meta)
            }
        }
        return meta
    }

    internal fun parseMoovAtom(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "mvhd") {
                parseMvhd(bytes, offset + 8, size - 8, meta)
            } else if (type == "udta") {
                parseUdta(bytes, offset + 8, size - 8, meta)
            }
            offset += size
        }
    }

    internal fun parseMvhd(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        if (length < 24) return
        val version = bytes[start].toInt()
        val (timescale, duration) =
            if (version == 1) {
                if (length < 32) return
                val ts = readBe32(bytes, start + 20)
                val dur = readBe64(bytes, start + 24)
                Pair(ts, dur)
            } else {
                val ts = readBe32(bytes, start + 12)
                val dur = readBe32(bytes, start + 16).toLong()
                Pair(ts, dur)
            }
        if (timescale > 0 && duration > 0) {
            meta.durationMs = (duration * 1000L) / timescale
        }
    }

    internal fun parseUdta(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "meta") {
                parseMetaAtom(bytes, offset + 12, size - 12, meta)
            }
            offset += size
        }
    }

    internal fun parseMetaAtom(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "ilst") {
                parseIlst(bytes, offset + 8, size - 8, meta)
            }
            offset += size
        }
    }

    internal fun parseIlst(bytes: ByteArray, start: Int, length: Int, meta: Mp4Metadata) {
        var offset = start
        val end = start + length
        while (offset + 8 <= end) {
            val size = readBe32(bytes, offset)
            if (size < 8 || offset + size > end) break
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            val text = extractDataAtomText(bytes, offset + 8, size - 8)

            when (type) {
                "©nam" -> meta.title = text
                "©ART" -> meta.artist = text
                "aART" -> meta.albumArtist = text
                "©alb" -> meta.album = text
                "©gen" -> meta.genre = text
                "©lyr" -> meta.lyrics = text
                "©day" -> meta.year = text
                "©cmt" -> meta.comment = text
                "desc" -> meta.description = text
                "trkn" -> {
                    val pair = extractTrkn(bytes, offset + 8, size - 8)
                    meta.trackNo = pair.first
                    meta.trackTotal = pair.second
                }
                "disk" -> {
                    val pair = extractDisk(bytes, offset + 8, size - 8)
                    meta.discNo = pair.first
                    meta.discTotal = pair.second
                }
            }
            offset += size
        }
    }

    internal fun extractDataAtomText(bytes: ByteArray, start: Int, length: Int): String? {
        var offset = start
        val end = start + length
        while (offset + 16 <= end) {
            val size = readBe32(bytes, offset)
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "data" && size >= 16 && offset + size <= end) {
                return String(bytes, offset + 16, size - 16, StandardCharsets.UTF_8).trim()
            }
            offset += if (size >= 8) size else 8
        }
        return null
    }

    internal fun extractTrkn(bytes: ByteArray, start: Int, length: Int): Pair<Int, Int> {
        var offset = start
        val end = start + length
        while (offset + 16 <= end) {
            val size = readBe32(bytes, offset)
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "data" && size >= 20 && offset + size <= end) {
                val trk =
                    ((bytes[offset + 18].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 19].toInt() and 0xFF)
                val tot =
                    ((bytes[offset + 20].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 21].toInt() and 0xFF)
                return Pair(trk, tot)
            }
            offset += if (size >= 8) size else 8
        }
        return Pair(0, 0)
    }

    internal fun extractDisk(bytes: ByteArray, start: Int, length: Int): Pair<Int, Int> {
        var offset = start
        val end = start + length
        while (offset + 16 <= end) {
            val size = readBe32(bytes, offset)
            val type = String(bytes, offset + 4, 4, StandardCharsets.ISO_8859_1)
            if (type == "data" && size >= 20 && offset + size <= end) {
                val dsk =
                    ((bytes[offset + 18].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 19].toInt() and 0xFF)
                val tot =
                    ((bytes[offset + 20].toInt() and 0xFF) shl 8) or
                        (bytes[offset + 21].toInt() and 0xFF)
                return Pair(dsk, tot)
            }
            offset += if (size >= 8) size else 8
        }
        return Pair(0, 0)
    }

    internal fun parseOggComments(bytes: ByteArray): Map<String, String> {
        val tags = mutableMapOf<String, String>()
        val needleVorbis = "vorbis".toByteArray(StandardCharsets.ISO_8859_1)
        val needleOpus = "OpusTags".toByteArray(StandardCharsets.ISO_8859_1)
        var p = indexOf(bytes, needleOpus)
        if (p >= 0) {
            p += needleOpus.size
        } else {
            p = indexOf(bytes, needleVorbis)
            if (p >= 0) p += needleVorbis.size
        }
        if (p < 0 || p + 4 > bytes.size) return tags

        val vendorLen = readLe32(bytes, p)
        p += 4 + vendorLen
        if (p + 4 <= bytes.size) {
            val count = readLe32(bytes, p)
            p += 4
            val maxComments = if (count in 1..200) count else if (count > 200) 200 else 0
            for (i in 0 until maxComments) {
                if (p + 4 > bytes.size) break
                val commentLen = readLe32(bytes, p)
                p += 4
                if (p + commentLen > bytes.size) break
                val comment = String(bytes, p, commentLen, StandardCharsets.UTF_8)
                p += commentLen
                val sep = comment.indexOf('=')
                if (sep > 0) {
                    val key = comment.substring(0, sep).uppercase()
                    val value = comment.substring(sep + 1)
                    if (key == "ARTIST") {
                        appendArtist(tags, key, value)
                    } else {
                        tags[key] = value
                    }
                }
            }
        }
        return tags
    }

    internal fun isWavContainer(b: ByteArray): Boolean {
        return b.size >= 12 &&
            b[0] == 'R'.code.toByte() &&
            b[1] == 'I'.code.toByte() &&
            b[2] == 'F'.code.toByte() &&
            b[3] == 'F'.code.toByte() &&
            b[8] == 'W'.code.toByte() &&
            b[9] == 'A'.code.toByte() &&
            b[10] == 'V'.code.toByte() &&
            b[11] == 'E'.code.toByte()
    }

    internal fun parseWav(bytes: ByteArray, fileSize: Long): Triple<Long, Int, Int> {
        if (!isWavContainer(bytes)) return Triple(0L, 44100, 1411)

        var offset = 12
        var byteRate = 0
        var sampleRate = 44100
        var dataSize = 0L

        while (offset + 8 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, StandardCharsets.ISO_8859_1)
            val chunkSize = readLe32(bytes, offset + 4).toLong() and 0xFFFFFFFFL
            val chunkDataOffset = offset + 8

            if (chunkId == "fmt " && chunkDataOffset + 16 <= bytes.size) {
                sampleRate = readLe32(bytes, chunkDataOffset + 4)
                byteRate = readLe32(bytes, chunkDataOffset + 8)
            } else if (chunkId == "data") {
                dataSize = chunkSize
                break
            }

            val step = 8L + chunkSize + (chunkSize and 1L)
            if (step <= 0 || offset + step > bytes.size) break
            offset += step.toInt()
        }

        if (dataSize <= 0L && fileSize > 44L) {
            dataSize = fileSize - 44L
        }

        val durationMs =
            if (byteRate > 0 && dataSize > 0L) {
                (dataSize * 1000L) / byteRate.toLong()
            } else {
                0L
            }

        val bitrateKbps = if (byteRate > 0) (byteRate * 8) / 1000 else 1411
        return Triple(durationMs, sampleRate, bitrateKbps)
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavMetadataParserTest.kt is part of Auxio.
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

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavMetadataParserTest {

    private fun createId3v23Bytes(frames: Map<String, String>): ByteArray =
        createId3v23BytesFrames(frames.toList())

    private fun createId3v23BytesFrames(frames: List<Pair<String, String>>): ByteArray {
        val frameStream = ByteArrayOutputStream()
        for ((id, value) in frames) {
            val valBytes = value.toByteArray(StandardCharsets.ISO_8859_1)
            frameStream.write(id.toByteArray(StandardCharsets.ISO_8859_1))
            val frameSize = 1 + valBytes.size
            frameStream.write((frameSize shr 24) and 0xFF)
            frameStream.write((frameSize shr 16) and 0xFF)
            frameStream.write((frameSize shr 8) and 0xFF)
            frameStream.write(frameSize and 0xFF)
            frameStream.write(0)
            frameStream.write(0)
            frameStream.write(0)
            frameStream.write(valBytes)
        }
        val frameBytes = frameStream.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(3)
        out.write(0)
        out.write(0)
        val size = frameBytes.size
        out.write((size shr 21) and 0x7F)
        out.write((size shr 14) and 0x7F)
        out.write((size shr 7) and 0x7F)
        out.write(size and 0x7F)
        out.write(frameBytes)
        return out.toByteArray()
    }

    private fun createFtyp(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 0, 20))
        out.write("ftypM4A ".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(byteArrayOf(0, 0, 0, 0))
        out.write("M4A ".toByteArray(StandardCharsets.ISO_8859_1))
        return out.toByteArray()
    }

    private fun createMoov(durationMs: Long): ByteArray {
        val mvhdOut = ByteArrayOutputStream()
        mvhdOut.write(byteArrayOf(0, 0, 0, 0x20))
        mvhdOut.write("mvhd".toByteArray(StandardCharsets.ISO_8859_1))
        mvhdOut.write(0)
        mvhdOut.write(ByteArray(11))
        mvhdOut.write(byteArrayOf(0, 0, 0x03, 0xE8.toByte())) // timescale = 1000
        mvhdOut.write(
            byteArrayOf(
                ((durationMs shr 24) and 0xFF).toByte(),
                ((durationMs shr 16) and 0xFF).toByte(),
                ((durationMs shr 8) and 0xFF).toByte(),
                (durationMs and 0xFF).toByte(),
            )
        )
        mvhdOut.write(ByteArray(4))
        val mvhdBytes = mvhdOut.toByteArray()

        val moovOut = ByteArrayOutputStream()
        val moovSize = 8 + mvhdBytes.size
        moovOut.write(
            byteArrayOf(
                (moovSize shr 24).toByte(),
                (moovSize shr 16).toByte(),
                (moovSize shr 8).toByte(),
                moovSize.toByte(),
            )
        )
        moovOut.write("moov".toByteArray(StandardCharsets.ISO_8859_1))
        moovOut.write(mvhdBytes)
        return moovOut.toByteArray()
    }

    private fun writeLe32(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFF).toInt())
        out.write(((value shr 8) and 0xFF).toInt())
        out.write(((value shr 16) and 0xFF).toInt())
        out.write(((value shr 24) and 0xFF).toInt())
    }

    private fun writeLe16(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }

    private fun createWavBytes(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        dataSize: Long,
        includeDataChunk: Boolean,
    ): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(StandardCharsets.ISO_8859_1))
        writeLe32(out, 36L + dataSize)
        out.write("WAVE".toByteArray(StandardCharsets.ISO_8859_1))
        out.write("fmt ".toByteArray(StandardCharsets.ISO_8859_1))
        writeLe32(out, 16L)
        writeLe16(out, 1)
        writeLe16(out, channels)
        writeLe32(out, sampleRate.toLong())
        writeLe32(out, byteRate.toLong())
        writeLe16(out, channels * bitsPerSample / 8)
        writeLe16(out, bitsPerSample)
        if (includeDataChunk) {
            out.write("data".toByteArray(StandardCharsets.ISO_8859_1))
            writeLe32(out, dataSize)
        }
        return out.toByteArray()
    }

    private fun createFlacBytes(comments: List<String>): ByteArray {
        val commentStream = ByteArrayOutputStream()
        commentStream.write(0)
        commentStream.write(0)
        commentStream.write(0)
        commentStream.write(0)
        val count = comments.size
        commentStream.write(count and 0xFF)
        commentStream.write((count shr 8) and 0xFF)
        commentStream.write((count shr 16) and 0xFF)
        commentStream.write((count shr 24) and 0xFF)
        for (c in comments) {
            val bytes = c.toByteArray(StandardCharsets.UTF_8)
            val len = bytes.size
            commentStream.write(len and 0xFF)
            commentStream.write((len shr 8) and 0xFF)
            commentStream.write((len shr 16) and 0xFF)
            commentStream.write((len shr 24) and 0xFF)
            commentStream.write(bytes)
        }
        val commentBytes = commentStream.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(0x84)
        val len = commentBytes.size
        out.write((len shr 16) and 0xFF)
        out.write((len shr 8) and 0xFF)
        out.write(len and 0xFF)
        out.write(commentBytes)
        return out.toByteArray()
    }

    @Test
    fun parseId3v2_metadataExpansion() {
        val parser = WebDavMetadataParser()
        val file = WebDavFileInfo("https://example.com/test.mp3", "test.mp3", 1000L, "Music")
        val id3Bytes =
            createId3v23Bytes(
                mapOf(
                    "TIT2" to "My Song",
                    "TPE1" to "Singer A",
                    "TALB" to "Greatest Hits",
                    "TPE2" to "Band AA",
                    "TCON" to "Electronic",
                    "TRCK" to "4/12",
                    "TPOS" to "1/2",
                )
            )
        val meta = parser.parseTags(file, id3Bytes)
        assertEquals("My Song", meta.title)
        assertEquals("Singer A", meta.artist)
        assertEquals("Greatest Hits", meta.album)
        assertEquals("Band AA", meta.albumArtist)
        assertEquals("Electronic", meta.genre)
        assertEquals(4, meta.trackNo)
        assertEquals(12, meta.trackTotal)
        assertEquals(1, meta.discNo)
        assertEquals(2, meta.discTotal)
    }

    @Test
    fun parseFlac_metadataExpansion() {
        val parser = WebDavMetadataParser()
        val file = WebDavFileInfo("https://example.com/track.flac", "track.flac", 5000L, "Music")
        val flacBytes =
            createFlacBytes(
                listOf(
                    "TITLE=Flac Song",
                    "ARTIST=Singer B",
                    "ALBUM=Flac Album",
                    "ALBUMARTIST=Orchestra B",
                    "GENRE=Classical",
                    "TRACKNUMBER=3",
                    "TRACKTOTAL=8",
                    "DISCNUMBER=2",
                    "DISCTOTAL=4",
                )
            )
        val meta = parser.parseTags(file, flacBytes)
        assertEquals("Flac Song", meta.title)
        assertEquals("Singer B", meta.artist)
        assertEquals("Flac Album", meta.album)
        assertEquals("Orchestra B", meta.albumArtist)
        assertEquals("Classical", meta.genre)
        assertEquals(3, meta.trackNo)
        assertEquals(8, meta.trackTotal)
        assertEquals(2, meta.discNo)
        assertEquals(4, meta.discTotal)
    }

    @Test
    fun webDavModel_fieldsAndDisc() {
        val meta =
            WebDavParsedMetadata(
                title = "Title",
                artist = "Artist",
                album = "Album",
                albumArtist = "Album Artist",
                genre = "Rock",
                trackNo = 4,
                trackTotal = 12,
                discNo = 1,
                discTotal = 2,
            )
        assertEquals("Title", meta.title)
        assertEquals("Album Artist", meta.albumArtist)
        assertEquals("Rock", meta.genre)
        assertEquals(4, meta.trackNo)
        assertEquals(12, meta.trackTotal)
        assertEquals(1, meta.discNo)
        assertEquals(2, meta.discTotal)
    }

    @Test
    fun namidaFormattingRules_trackAndDisc() {
        fun formatTrack(trackNo: Int, trackTotal: Int): String {
            return if (trackTotal > 0) "$trackNo / $trackTotal" else "$trackNo"
        }
        assertEquals("4 / 12", formatTrack(4, 12))
        assertEquals("4", formatTrack(4, 0))

        fun formatDisc(discNo: Int, discTotal: Int): String {
            return if (discTotal > 0) "$discNo / $discTotal" else "$discNo"
        }
        assertEquals("1 / 2", formatDisc(1, 2))
        assertEquals("1", formatDisc(1, 0))
    }

    @Test
    fun albumFallback_neverUsesWebDavRoot() {
        val parser = WebDavMetadataParser()
        // 场景 1：标签为空，且父目录为 WebDAV / 空，严禁使用 "WebDAV" 作为专辑名
        val rootFile =
            WebDavFileInfo(
                "https://example.com/dav/WebDAV/01.Track.mp3",
                "01.Track.mp3",
                1000L,
                "WebDAV",
            )
        val meta1 = parser.parseTags(rootFile, ByteArray(0))
        org.junit.Assert.assertNotEquals("WebDAV", meta1.album)
        assertEquals("Track", meta1.title)
        assertEquals("Track", meta1.album)

        // 场景 2：标签为空，但有真实合法的父文件夹名（如 [RJ123456] 某专辑）
        val subDirFile =
            WebDavFileInfo(
                "https://example.com/dav/[RJ123456] MyAlbum/01.Track.mp3",
                "01.Track.mp3",
                1000L,
                "[RJ123456] MyAlbum",
            )
        val meta2 = parser.parseTags(subDirFile, ByteArray(0))
        assertEquals("MyAlbum", meta2.album)
        assertEquals("RJ123456", meta2.rjCode)

        // 场景 3：标签中自带 ALBUM，必须优先使用真实 ALBUM 标签
        val id3Bytes = createId3v23Bytes(mapOf("TALB" to "Real Album Name"))
        val meta3 = parser.parseTags(subDirFile, id3Bytes)
        assertEquals("Real Album Name", meta3.album)
    }

    @Test
    fun id3Duration_parsedFromTLEN() {
        val parser = WebDavMetadataParser()
        val file = WebDavFileInfo("https://example.com/song.mp3", "song.mp3", 1000000L, "Music")
        val id3Bytes =
            createId3v23Bytes(mapOf("TIT2" to "Song", "TALB" to "Album", "TLEN" to "245000"))
        val meta = parser.parseTags(file, id3Bytes)
        assertEquals(245000L, meta.durationMs)
    }

    @Test
    fun flacDuration_parsedFromStreaminfo() {
        val parser = WebDavMetadataParser()
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(0) // blockType = 0 (STREAMINFO), isLast = false
        out.write(0)
        out.write(0)
        out.write(34) // length = 34
        val streamInfo = ByteArray(34)
        // sampleRate = 44100 (0x0AC44) -> bytes[10]=0x0A, bytes[11]=0xC4, bytes[12]高4位=0x40
        streamInfo[10] = 0x0A.toByte()
        streamInfo[11] = 0xC4.toByte()
        streamInfo[12] = 0x40.toByte()
        // totalSamples = 44100 * 200 = 8,820,000 (0x869520) -> duration 应为 200,000 ms (200秒)
        // 36位：streamInfo[13]低4位=0, streamInfo[14]=0x00, streamInfo[15]=0x86, streamInfo[16]=0x95,
        // streamInfo[17]=0x20
        streamInfo[13] = 0x00.toByte()
        streamInfo[14] = 0x00.toByte()
        streamInfo[15] = 0x86.toByte()
        streamInfo[16] = 0x95.toByte()
        streamInfo[17] = 0x20.toByte()
        out.write(streamInfo)

        val file =
            WebDavFileInfo("https://example.com/song.flac", "song.flac", 5000000L, "AlbumDir")
        val meta = parser.parseTags(file, out.toByteArray())
        assertEquals(200_000L, meta.durationMs)
    }

    @Test
    fun wavDuration_parsedFromFmtAndDataChunks() {
        val parser = WebDavMetadataParser()
        val dataSize = 1_920_000L
        val file =
            WebDavFileInfo("https://example.com/track.wav", "track.wav", 44L + dataSize, "Music")
        val meta =
            parser.parseTags(file, createWavBytes(48000, 2, 16, dataSize, includeDataChunk = true))
        assertEquals(10_000L, meta.durationMs)
        assertEquals(48000, meta.sampleRateHz)
        assertEquals(1536, meta.bitrateKbps)
    }

    @Test
    fun wavDuration_fallsBackToFileSizeWhenDataChunkIsMissing() {
        val parser = WebDavMetadataParser()
        val dataSize = 384_000L
        val file =
            WebDavFileInfo("https://example.com/stream.wav", "stream.wav", 44L + dataSize, "Music")
        val meta =
            parser.parseTags(file, createWavBytes(48000, 2, 16, dataSize, includeDataChunk = false))
        assertEquals(2_000L, meta.durationMs)
        assertEquals(48000, meta.sampleRateHz)
    }

    @Test
    fun bonusDirDoesNotOverrideAlbumName() {
        val parser = WebDavMetadataParser()
        val file =
            WebDavFileInfo(
                url = "https://h/[社团名][RJ12345678] 作品名 (CV 声优)/购入特典/pv.m4a",
                name = "pv.m4a",
                size = 1000L,
                parentDirName = "购入特典",
            )
        val meta = parser.parseTags(file, ByteArray(0))
        assertEquals("作品名", meta.album)
    }

    @Test
    fun m4aTail_parsesMoovWhenHeadLacksMoov() {
        val parser = WebDavMetadataParser()
        val file =
            WebDavFileInfo(
                url = "https://h/album/pv.m4a",
                name = "pv.m4a",
                size = 1048576L,
                parentDirName = "album",
            )

        // Head: ftyp (20 bytes) + mdat with size 1MB (8 bytes header + 4 dummy bytes)
        val headOut = ByteArrayOutputStream()
        headOut.write(byteArrayOf(0x00, 0x00, 0x00, 0x14))
        headOut.write("ftypM4A ".toByteArray(StandardCharsets.ISO_8859_1))
        headOut.write(byteArrayOf(0, 0, 0, 0))
        headOut.write("M4A ".toByteArray(StandardCharsets.ISO_8859_1))
        // mdat atom header (size = 1MB, which is larger than headOut)
        headOut.write(byteArrayOf(0x00, 0x10, 0x00, 0x00))
        headOut.write("mdat".toByteArray(StandardCharsets.ISO_8859_1))
        headOut.write(byteArrayOf(0, 0, 0, 0))
        val head = headOut.toByteArray()

        // Tail: moov (size 40) containing mvhd (size 32)
        val mvhdOut = ByteArrayOutputStream()
        mvhdOut.write(byteArrayOf(0x00, 0x00, 0x00, 0x20))
        mvhdOut.write("mvhd".toByteArray(StandardCharsets.ISO_8859_1))
        mvhdOut.write(0) // version = 0
        mvhdOut.write(ByteArray(11)) // padding 11 bytes
        // timescale = 1000
        mvhdOut.write(byteArrayOf(0x00, 0x00, 0x03, 0xE8.toByte()))
        // duration = 60000
        mvhdOut.write(byteArrayOf(0x00, 0x00, 0xEA.toByte(), 0x60))
        mvhdOut.write(ByteArray(4)) // remaining padding 4 bytes
        val mvhdBytes = mvhdOut.toByteArray()

        val moovOut = ByteArrayOutputStream()
        val moovSize = 8 + mvhdBytes.size
        moovOut.write(
            byteArrayOf(
                (moovSize shr 24).toByte(),
                (moovSize shr 16).toByte(),
                (moovSize shr 8).toByte(),
                moovSize.toByte(),
            )
        )
        moovOut.write("moov".toByteArray(StandardCharsets.ISO_8859_1))
        moovOut.write(mvhdBytes)
        val tail = moovOut.toByteArray()

        assertEquals(0L, parser.parseTags(file, head).durationMs)
        assertEquals(60000L, parser.parseTags(file, head, tail).durationMs)
    }

    @Test
    fun isBonusDirName_detectsTryItAndVariants() {
        assertTrue(WebDavMetadataParser.isBonusDirName("tryit"))
        assertTrue(WebDavMetadataParser.isBonusDirName("Try It"))
        assertTrue(WebDavMetadataParser.isBonusDirName("try  it"))
        assertTrue(WebDavMetadataParser.isBonusDirName("体験版"))
        assertTrue(WebDavMetadataParser.isBonusDirName("【购入特典】"))
        assertTrue(WebDavMetadataParser.isBonusDirName("PV"))
        assertFalse(WebDavMetadataParser.isBonusDirName("Disc 1"))
        assertFalse(WebDavMetadataParser.isBonusDirName("Main Tracks"))
    }

    @Test
    fun m4aFastStart_clampedMoovExtractsDurationAndExposesDeclaredSize() {
        val parser = WebDavMetadataParser()
        val file =
            WebDavFileInfo(
                url = "http://example.com/test.m4a",
                name = "test.m4a",
                size = 10_000_000L,
                parentDirName = "Album",
            )

        // 1. ftyp (28 bytes: 4 size + 4 type + 20 body)
        val ftypOut = ByteArrayOutputStream()
        ftypOut.write(byteArrayOf(0, 0, 0, 28))
        ftypOut.write("ftyp".toByteArray(StandardCharsets.ISO_8859_1))
        ftypOut.write(ByteArray(20))
        val ftypBytes = ftypOut.toByteArray()
        assertEquals(28, ftypBytes.size)

        // 2. mvhd (32 bytes payload: timescale=1000, duration=120000 -> 120s)
        val mvhdOut = ByteArrayOutputStream()
        mvhdOut.write(byteArrayOf(0x00, 0x00, 0x00, 0x20))
        mvhdOut.write("mvhd".toByteArray(StandardCharsets.ISO_8859_1))
        mvhdOut.write(0) // version = 0
        mvhdOut.write(ByteArray(11)) // padding 11 bytes
        mvhdOut.write(byteArrayOf(0x00, 0x00, 0x03, 0xE8.toByte())) // timescale = 1000
        mvhdOut.write(
            byteArrayOf(0x00, 0x01, 0xD4.toByte(), 0xC0.toByte())
        ) // duration = 120000 (0x0001D4C0)
        mvhdOut.write(ByteArray(4))
        val mvhdBytes = mvhdOut.toByteArray()

        // 3. moov: declared size = 600KB (614400 bytes), but buffer only contains 256KB
        val declaredMoovSize = 614400
        val headOut = ByteArrayOutputStream()
        headOut.write(ftypBytes)
        // moov atom header
        headOut.write(
            byteArrayOf(
                (declaredMoovSize shr 24).toByte(),
                (declaredMoovSize shr 16).toByte(),
                (declaredMoovSize shr 8).toByte(),
                declaredMoovSize.toByte(),
            )
        )
        headOut.write("moov".toByteArray(StandardCharsets.ISO_8859_1))
        headOut.write(mvhdBytes)
        // fill up to 256KB (262144 bytes)
        val currentSize = headOut.size()
        headOut.write(ByteArray(262144 - currentSize))
        val head = headOut.toByteArray()
        assertEquals(262144, head.size)

        // findMoovAtom 断言
        val moovInfo = parser.findMoovAtom(head)
        assertNotNull(moovInfo)
        assertEquals(614400L, moovInfo!!.declaredSize)
        val availableInHead = head.size - moovInfo.atomOffset
        assertTrue(moovInfo.declaredSize > availableInHead)
        assertEquals(262144 - 28 - 8, moovInfo.clampedLength)

        // 断言 parseTags 即使在被截断的 256KB 头部缓冲下也能解析出 120000L 时长
        val parsed = parser.parseTags(file, head)
        assertEquals(120000L, parsed.durationMs)

        // 断言坏 atom（size=3）被当作终止，返回 null，不造成死循环
        val badAtomBytes = ByteArray(100)
        badAtomBytes[0] = 0
        badAtomBytes[1] = 0
        badAtomBytes[2] = 0
        badAtomBytes[3] = 3 // size = 3
        System.arraycopy("test".toByteArray(StandardCharsets.ISO_8859_1), 0, badAtomBytes, 4, 4)
        assertNull(parser.findMoovAtom(badAtomBytes))
    }

    @Test
    fun mp3Duration_withFullBufferOrAudioHeadCalculatesDuration_andTruncatedReturnsZero() {
        val parser = WebDavMetadataParser()
        val file =
            WebDavFileInfo(
                url = "http://example.com/test.mp3",
                name = "test.mp3",
                size = 5_000_000L,
                parentDirName = "Album",
            )

        // 构造 300KB 的 ID3v2 标签 (synchsafe = 300 * 1024 - 10 = 307190)
        val tagPayloadSize = 307190
        val id3Header = ByteArray(10)
        id3Header[0] = 'I'.code.toByte()
        id3Header[1] = 'D'.code.toByte()
        id3Header[2] = '3'.code.toByte()
        id3Header[3] = 3 // version 2.3
        id3Header[4] = 0
        id3Header[5] = 0
        id3Header[6] = ((tagPayloadSize shr 21) and 0x7F).toByte()
        id3Header[7] = ((tagPayloadSize shr 14) and 0x7F).toByte()
        id3Header[8] = ((tagPayloadSize shr 7) and 0x7F).toByte()
        id3Header[9] = (tagPayloadSize and 0x7F).toByte()

        val fullTagSize = parser.id3v2Size(id3Header)
        assertEquals(307200, fullTagSize) // 300KB

        // 构造标准 MPEG 1 Layer III CBR 帧 (128 kbps, 44.1 kHz, Stereo)
        val frameHeader = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)
        val audioBytes = ByteArray(4096)
        System.arraycopy(frameHeader, 0, audioBytes, 0, 4)

        // 1. 只有 256KB 的截断缓冲（仅包含部分 ID3 标签，无音频）：断言返回 0
        val truncatedBuffer = ByteArray(262144)
        System.arraycopy(id3Header, 0, truncatedBuffer, 0, 10)
        val truncatedParsed = parser.parseTags(file, truncatedBuffer)
        assertEquals(0L, truncatedParsed.durationMs)

        // 2. 传入独立音频缓冲 audioHead：断言解析出 > 0 且合理时长
        // 音频大小 = 5_000_000 - 307200 = 4,692,800 bytes
        // 128 kbps = 16,000 bytes/s -> 4692800 / 16000 = 293.3s = 293300 ms
        val parsedWithAudioHead = parser.parseTags(file, truncatedBuffer, audioHead = audioBytes)
        assertTrue("Duration should be > 0", parsedWithAudioHead.durationMs > 0L)
        assertTrue(
            "Duration should be around 293s",
            parsedWithAudioHead.durationMs in 280_000L..310_000L,
        )

        // 3. 完整缓冲（300KB ID3 + 4KB 音频）：断言解析成功
        val fullBuffer = ByteArray(307200 + 4096)
        System.arraycopy(id3Header, 0, fullBuffer, 0, 10)
        System.arraycopy(frameHeader, 0, fullBuffer, 307200, 4)
        val parsedFull = parser.parseTags(file, fullBuffer)
        assertEquals(parsedWithAudioHead.durationMs, parsedFull.durationMs)
    }

    @Test
    fun parseDoujinFolderName_prefixCvExtractsCvAndLeavesRestUntouched() {
        // 1. 前缀式 CV.主水Ash_新婚SEX漬け…快楽堕ち → cvs=主水Ash、albumName 不含 CV. 前缀、首括号不被当 circle
        val res = WebDavMetadataParser.parseDoujinFolderName("CV.主水Ash_【※性癖歪み注意】新婚SEX漬け…快楽堕ち")
        assertEquals("主水Ash", res.cvs)
        assertEquals("【※性癖歪み注意】新婚SEX漬け…快楽堕ち", res.albumName)
        assertNull(res.circle)
    }

    @Test
    fun parseDoujinFolderName_bracketCvExtractsCvWithoutDot_andStripsLanguage() {
        // 2. 括号式 【CV.主水Ash】【满满…】…（日文版） → cvs=主水Ash（不带点）、日文版 不被当 CV 且从标题剥掉
        val res = WebDavMetadataParser.parseDoujinFolderName("【CV.主水Ash】【满满…】作品名（日文版）")
        assertEquals("主水Ash", res.cvs)
        org.junit.Assert.assertNotEquals(".主水Ash", res.cvs)
        org.junit.Assert.assertNotEquals("日文版", res.cvs)
        assertEquals("作品名", res.albumName)
        org.junit.Assert.assertNotEquals("CV.主水Ash", res.circle)
    }

    @Test
    fun parseDoujinFolderName_tailCvRegressionIntact() {
        // 3. (CV 茶介) 尾部式回归不破
        val res = WebDavMetadataParser.parseDoujinFolderName("[社团名] 作品名 (CV 茶介)")
        assertEquals("茶介", res.cvs)
        assertEquals("社团名", res.circle)
        assertEquals("作品名", res.albumName)
    }

    @Test
    fun mp4TailStartingMidMdat_stillParsesMoov() {
        val parser = WebDavMetadataParser()
        val file = WebDavFileInfo("https://h/a.m4a", "a.m4a", 2_000_000L, "Album")

        val head =
            ByteArrayOutputStream()
                .apply {
                    write(createFtyp())
                    write(byteArrayOf(0x00, 0x10, 0x00, 0x00)) // mdat 声明为 1MB，head 内只有表头
                    write("mdat".toByteArray(StandardCharsets.ISO_8859_1))
                }
                .toByteArray()

        // 真实尾部缓冲从 mdat 中间开始，前 5000 字节是不可解析的音频数据
        val tail =
            ByteArrayOutputStream()
                .apply {
                    write(ByteArray(5000) { 0xAB.toByte() })
                    write(createMoov(60_000L))
                }
                .toByteArray()

        assertEquals(0L, parser.parseTags(file, head).durationMs)
        assertEquals(60_000L, parser.parseTags(file, head, tail = tail).durationMs)
    }

    @Test
    fun mp4MoovAfterHead_isLocatedByTopLevelAtomOffset() {
        val parser = WebDavMetadataParser()
        val ftyp = createFtyp()
        val mdatSize = 1_048_576
        val head =
            ByteArrayOutputStream()
                .apply {
                    write(ftyp)
                    write(byteArrayOf(0x00, 0x10, 0x00, 0x00))
                    write("mdat".toByteArray(StandardCharsets.ISO_8859_1))
                    write(ByteArray(4096))
                }
                .toByteArray()

        val moov = createMoov(120_000L)
        val fileSize = (ftyp.size + mdatSize + moov.size).toLong()
        assertEquals(ftyp.size + mdatSize.toLong(), parser.nextTopLevelAtomOffset(head, fileSize))

        val file = WebDavFileInfo("https://h/b.m4a", "b.m4a", fileSize, "Album")
        val probeChunk =
            ByteArrayOutputStream()
                .apply {
                    write(ByteArray(2048) { 0x11.toByte() }) // 探测块前部可能仍在 mdat 内
                    write(moov)
                }
                .toByteArray()

        assertNull(parser.findMoovAtom(probeChunk))
        assertNotNull(parser.findMoovAtomAnywhere(probeChunk, endsAtBufferEnd = true))
        assertEquals(120_000L, parser.parseTags(file, head, moov = probeChunk).durationMs)
    }

    @Test
    fun id3PrefixedMp4_isParsedAsMp4InsteadOfId3() {
        val parser = WebDavMetadataParser()
        val id3 = createId3v23Bytes(mapOf("TIT2" to "ID3 Title"))
        val bytes =
            ByteArrayOutputStream()
                .apply {
                    write(id3)
                    write(createFtyp())
                    write(createMoov(90_000L))
                }
                .toByteArray()
        val file = WebDavFileInfo("https://h/pose.mp3", "pose.mp3", bytes.size.toLong(), "Album")

        val meta = parser.parseTags(file, bytes)
        assertEquals(90_000L, meta.durationMs)
        // 走 MP4 分支时不应再采用 ID3 标题
        assertEquals("pose", meta.title)
    }

    @Test
    fun id3TagLargerThanHead_usesMp4HintOffset() {
        val parser = WebDavMetadataParser()
        val id3 = createId3v23Bytes(mapOf("TIT2" to "ID3 Title"))
        val moov = createMoov(90_000L)
        val file = WebDavFileInfo("https://h/pose.mp3", "pose.mp3", 5_000_000L, "Album")

        // head 只装得下 ID3 标签，MP4 数据在标签之后
        val meta = parser.parseTags(file, id3, moov = moov, mp4HintOffset = id3.size)
        assertEquals(90_000L, meta.durationMs)
    }

    @Test
    fun duplicateArtistTags_areMergedInsteadOfOverwritten() {
        val parser = WebDavMetadataParser()

        val flacFile = WebDavFileInfo("https://h/a/t.flac", "t.flac", 1000L, "Album")
        val flac =
            parser.parseTags(
                flacFile,
                createFlacBytes(listOf("TITLE=Track", "ARTIST=月山岳", "ARTIST=六条銀")),
            )
        assertEquals(listOf("月山岳", "六条銀"), flac.artists)

        val id3File = WebDavFileInfo("https://h/a/t.mp3", "t.mp3", 1000L, "Album")
        val id3 =
            parser.parseTags(
                id3File,
                createId3v23BytesFrames(
                    listOf("TIT2" to "Track", "TPE1" to "SingerA", "TPE1" to "SingerB")
                ),
            )
        assertEquals(listOf("SingerA", "SingerB"), id3.artists)
    }

    @Test
    fun flacZeroTotalSamples_isEstimatedFromTailFrameHeader() {
        val parser = WebDavMetadataParser()
        val frame = createFlacFrame(120_000L, blockSizeCode = 12) // 固定块 4096
        val tail =
            ByteArrayOutputStream()
                .apply {
                    write(ByteArray(37) { 0x55.toByte() })
                    write(frame)
                    write(ByteArray(16)) // 帧体载荷
                }
                .toByteArray()

        val expected = (120_001L * 4096L * 1000L) / 44_100L
        assertEquals(expected, parser.estimateFlacDurationFromTail(tail, 44_100))

        // CRC 被破坏的伪同步字不能被当成帧
        val broken = tail.copyOf()
        val crcIndex = 37 + frame.size - 1
        broken[crcIndex] = (broken[crcIndex].toInt() xor 0xFF).toByte()
        assertEquals(0L, parser.estimateFlacDurationFromTail(broken, 44_100))
    }

    @Test
    fun mp3LongerThanThreeHours_usesInfoFrameCount() {
        val parser = WebDavMetadataParser()
        val frames = 1_103_337L
        val audio = ByteArray(128)
        audio[0] = 0xFF.toByte()
        audio[1] = 0xFB.toByte() // MPEG1 Layer III
        audio[2] = 0x90.toByte() // 128kbps 44.1kHz
        audio[3] = 0x00
        "Info".toByteArray(StandardCharsets.ISO_8859_1).copyInto(audio, 36)
        audio[40] = 0
        audio[41] = 0
        audio[42] = 0
        audio[43] = 1 // flags: 有帧数
        audio[44] = ((frames shr 24) and 0xFF).toByte()
        audio[45] = ((frames shr 16) and 0xFF).toByte()
        audio[46] = ((frames shr 8) and 0xFF).toByte()
        audio[47] = (frames and 0xFF).toByte()

        val file = WebDavFileInfo("https://h/long.mp3", "long.mp3", 3_000_000_000L, "Album")
        val meta = parser.parseTags(file, createId3v23Bytes(emptyMap()) + audio)
        assertEquals((frames * 1152L * 1000L) / 44_100L, meta.durationMs)
        assertTrue(meta.durationMs > 3L * 3600 * 1000)
    }

    private fun createFlacFrame(number: Long, blockSizeCode: Int): ByteArray {
        // FLAC 帧头里的帧号是按 UTF-8 变体编码的
        val numberBytes =
            when {
                number < 0x80 -> byteArrayOf(number.toByte())
                number < 0x800 ->
                    byteArrayOf(
                        (0xC0 or (number shr 6).toInt()).toByte(),
                        (0x80 or (number and 0x3F).toInt()).toByte(),
                    )
                number < 0x10000 ->
                    byteArrayOf(
                        (0xE0 or (number shr 12).toInt()).toByte(),
                        (0x80 or ((number shr 6) and 0x3F).toInt()).toByte(),
                        (0x80 or (number and 0x3F).toInt()).toByte(),
                    )
                else ->
                    byteArrayOf(
                        (0xF0 or (number shr 18).toInt()).toByte(),
                        (0x80 or ((number shr 12) and 0x3F).toInt()).toByte(),
                        (0x80 or ((number shr 6) and 0x3F).toInt()).toByte(),
                        (0x80 or (number and 0x3F).toInt()).toByte(),
                    )
            }
        val body =
            ByteArrayOutputStream()
                .apply {
                    write(0xFF)
                    write(0xF8) // 固定块流
                    write((blockSizeCode shl 4) or 9) // 采样率码 9 = 44.1kHz
                    write(0x00)
                    write(numberBytes)
                }
                .toByteArray()

        var crc = 0
        for (b in body) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc =
                    if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF
                    else (crc shl 1) and 0xFF
            }
        }
        return body + byteArrayOf(crc.toByte())
    }
}

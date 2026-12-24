/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * RemoteZipReaderTest.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.zip

import android.content.Context
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavMetadataParser
import org.oxycblt.auxio.webdav.WebDavParsedMetadata

/**
 * Pure JVM unit tests for [RemoteZipReader].
 *
 * Only junit + mockk are used (no Robolectric). `android.net.Uri.parse` is statically mocked so
 * that real `file://` archives on disk can drive the full EOCD / Central Directory / Range-read
 * pipeline. `android.util.LruCache` is a no-op stub under `returnDefaultValues = true`, so no
 * assertions rely on index caching.
 */
class RemoteZipReaderTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var reader: RemoteZipReader

    private val gbk = Charset.forName("GBK")
    private val ms932 = Charset.forName("MS932")

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val url = firstArg<String>()
            mockk<Uri> { every { path } returns url.removePrefix("file://") }
        }
        context = mockk(relaxed = true)
        every { context.cacheDir } returns tmp.newFolder("cache")
        val settings = mockk<WebDavSettings>()
        val passwordStore = mockk<ZipPasswordStore>()
        every { passwordStore.getPassword(any()) } returns null
        reader = RemoteZipReader(context, settings, passwordStore)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    // ------------------------------------------------------------------------------------------
    // 1. Filename decoding: UTF-8 / Info-ZIP 0x7075 / GBK vs MS932 joint scoring
    // ------------------------------------------------------------------------------------------

    @Test
    fun `decodeEntryName prefers UTF-8 when flag set or bytes are valid UTF-8`() {
        val utf8 = "音乐.mp3".toByteArray(StandardCharsets.UTF_8)
        assertEquals("音乐.mp3", reader.decodeEntryName(utf8, isUtf8Flag = true))
        // No EFS flag, but the bytes themselves are valid UTF-8 -> still UTF-8.
        assertEquals("音乐.mp3", reader.decodeEntryName(utf8, isUtf8Flag = false))
        assertEquals("readme.txt", reader.decodeEntryName("readme.txt".toByteArray(), false))
    }

    @Test
    fun `decodeEntryName decodes GBK legacy names with GBK preference`() {
        val bytes = "中文歌曲.mp3".toByteArray(gbk)
        assertEquals("中文歌曲.mp3", reader.decodeEntryName(bytes, false, preferredLegacy = gbk))
    }

    @Test
    fun `decodeEntryName decodes MS932 legacy names with MS932 preference`() {
        val bytes = "テスト.flac".toByteArray(ms932)
        assertEquals("テスト.flac", reader.decodeEntryName(bytes, false, preferredLegacy = ms932))
    }

    @Test
    fun `chooseBestLegacyCharset picks GBK for Chinese and never halfwidth katakana`() {
        val samples = listOf("中文歌曲.mp3", "华语经典.flac", "周杰伦-晴天.mp3").map { it.toByteArray(gbk) }
        val chosen = reader.chooseBestLegacyCharset(samples)
        assertEquals(gbk, chosen)
        // The GBK decoding must not degenerate into halfwidth katakana (the classic MS932 mojibake).
        for (bytes in samples) {
            val decoded = String(bytes, chosen)
            assertTrue(decoded.none { it.code in 0xFF61..0xFF9F })
            assertFalse(decoded.contains('\uFFFD'))
        }
    }

    @Test
    fun `chooseBestLegacyCharset picks MS932 for Japanese kana names`() {
        val samples = listOf("テスト.flac", "あいうえお.mp3", "カテゴリー").map { it.toByteArray(ms932) }
        assertEquals(ms932, reader.chooseBestLegacyCharset(samples))
    }

    @Test
    fun `scoreDecodedName rewards kana and CJK and penalizes mojibake signals`() {
        assertEquals(-100, reader.scoreDecodedName("\uFFFD"))
        assertEquals(-20, reader.scoreDecodedName("\u0000"))
        assertEquals(-20, reader.scoreDecodedName("\uE000")) // Private Use Area
        assertEquals(-12, reader.scoreDecodedName("ｱ")) // halfwidth katakana U+FF71
        assertEquals(6, reader.scoreDecodedName("あ")) // hiragana
        assertEquals(6, reader.scoreDecodedName("ア")) // fullwidth katakana
        assertEquals(2, reader.scoreDecodedName("中"))
        assertEquals(1, reader.scoreDecodedName("a"))
        assertTrue(reader.scoreDecodedName("中文歌曲") > reader.scoreDecodedName("ﾁｭｳｺﾞｸ"))
    }

    // ------------------------------------------------------------------------------------------
    // 2. Real ZIP byte streams: EOCD / Central Directory, STORE / DEFLATE, nested ZIP
    // ------------------------------------------------------------------------------------------

    @Test
    fun `loadIndex parses real zip and readEntryBytes handles STORE and DEFLATE`() {
        val stored = "Hello Auxio".toByteArray()
        val deflated = "A".repeat(5000).toByteArray()
        val zipBytes =
            realZipBytes { zos ->
                putStored(zos, "hello.txt", stored)
                putStored(zos, "docs/", ByteArray(0))
                putDeflated(zos, "docs/deflated.txt", deflated)
            }
        val url = tempZipUrl("real.zip", zipBytes)

        val index = reader.loadIndex(url)
        assertEquals(3, index.entries.size)
        assertFalse(index.hasEncryptedEntries)

        val hello = index.findEntry("hello.txt")!!
        assertTrue(hello.isPlainStore)
        assertEquals(ZipEntryMeta.METHOD_STORE, hello.compressionMethod)
        assertArrayEquals(stored, reader.readEntryBytes(url, hello))

        val def = index.findEntry("docs/deflated.txt")!!
        assertEquals(ZipEntryMeta.METHOD_DEFLATE, def.actualCompressionMethod)
        assertTrue(def.compressedSize < def.uncompressedSize)
        assertArrayEquals(deflated, reader.readEntryBytes(url, def))

        val (rootDirs, rootFiles) = index.listDirectory("")
        assertEquals(listOf("docs"), rootDirs)
        assertEquals(listOf("hello.txt"), rootFiles.map { it.fileName })
        assertEquals(listOf("deflated.txt"), index.listDirectory("docs").second.map { it.fileName })

        // STORE slice = direct byte-range read; DEFLATE slice = stream skip + read (clamped).
        assertArrayEquals("Auxio".toByteArray(), reader.readEntrySlice(url, hello, 6L, 5)!!)
        assertArrayEquals(
            "A".repeat(10).toByteArray(),
            reader.readEntrySlice(url, def, 4990L, 20)!!,
        )
    }

    @Test
    fun `loadIndex prefers Info-ZIP 0x7075 unicode extra and validates its CRC32`() {
        val oldGbk1 = "旧名.mp3".toByteArray(gbk)
        val oldGbk2 = "旧名.flac".toByteArray(gbk)
        val zipBytes =
            buildRawZip(
                listOf(
                    RawSpec(oldGbk1, "a".toByteArray(), cdExtra = unicodePathExtra(oldGbk1, "新名.mp3")),
                    // Wrong NameCRC32 -> extra field must be ignored, legacy GBK name wins.
                    RawSpec(
                        oldGbk2,
                        "b".toByteArray(),
                        cdExtra = unicodePathExtra(oldGbk2, "新名.flac", crcOverride = 0x12345678L),
                    ),
                )
            )
        val index = reader.loadIndex(tempZipUrl("unicode-extra.zip", zipBytes))
        assertEquals(listOf("新名.mp3", "旧名.flac"), index.entries.map { it.path })
    }

    @Test
    fun `loadIndex decodes a fully GBK archive via joint charset scoring`() {
        val names = listOf("中文歌曲.mp3", "华语经典.flac", "周杰伦-晴天.mp3")
        val zipBytes =
            buildRawZip(
                names.map { RawSpec(it.toByteArray(gbk), "x".toByteArray()) },
                comment = "打包注释",
            )
        val index = reader.loadIndex(tempZipUrl("gbk.zip", zipBytes))
        assertEquals(names, index.entries.map { it.path })
        assertTrue(index.entries.all { e -> e.path.none { it.code in 0xFF61..0xFF9F } })
    }

    @Test
    fun `loadIndex decodes a fully MS932 archive via joint charset scoring`() {
        val zipBytes =
            buildRawZip(
                listOf(
                    RawSpec("テスト.flac".toByteArray(ms932), "x".toByteArray()),
                    RawSpec("あいうえお.mp3".toByteArray(ms932), "y".toByteArray()),
                    RawSpec("音楽/".toByteArray(ms932), ByteArray(0)),
                )
            )
        val index = reader.loadIndex(tempZipUrl("ms932.zip", zipBytes))
        assertEquals(listOf("テスト.flac", "あいうえお.mp3", "音楽/"), index.entries.map { it.path })
        assertTrue(index.findEntry("音楽/")!!.isDirectory)
    }

    @Test
    fun `nested zip URLs read through STORE zero-copy and DEFLATE disk cache`() {
        val innerContent = "嵌套 ZIP 内容".toByteArray()
        val innerZip = realZipBytes { zos -> putDeflated(zos, "inner/song.txt", innerContent) }
        val outerZip =
            realZipBytes { zos ->
                putStored(zos, "pack/inner.zip", innerZip)
                putDeflated(zos, "pack/inner_deflated.zip", innerZip)
            }
        val outerUrl = tempZipUrl("outer.zip", outerZip)

        // STORE inner archive: instant, zero-copy range reads into the outer file.
        val storeNestedUrl = ZipUrl.build(outerUrl, "pack/inner.zip")
        assertTrue(reader.isNestedZipReadyInstantly(storeNestedUrl))
        val storeIndex = reader.loadIndex(storeNestedUrl)
        assertEquals(innerZip.size.toLong(), storeIndex.archiveSize)
        val storeEntry = storeIndex.findEntry("inner/song.txt")!!
        assertArrayEquals(innerContent, reader.readEntryBytes(storeNestedUrl, storeEntry))

        // DEFLATE inner archive: extracted on demand into the stream cache dir, then read.
        val deflateNestedUrl = ZipUrl.build(outerUrl, "pack/inner_deflated.zip")
        val deflateIndex = reader.loadIndex(deflateNestedUrl)
        val deflateEntry = deflateIndex.findEntry("inner/song.txt")!!
        assertArrayEquals(innerContent, reader.readEntryBytes(deflateNestedUrl, deflateEntry))
        assertTrue(reader.streamCacheDir().isDirectory)
        assertTrue((reader.streamCacheDir().listFiles()?.size ?: 0) > 0)

        assertFalse(reader.isNestedZipReadyInstantly(outerUrl))
    }

    // ------------------------------------------------------------------------------------------
    // 3. Cache trimming: keepFile protection and eviction policy
    // ------------------------------------------------------------------------------------------

    @Test
    fun `trimCacheDir protects keepFile, ignores part files and evicts zip last`() {
        val dir = tmp.newFolder("trim")
        fun file(name: String, size: Int, mtime: Long): File =
            File(dir, name).apply {
                writeBytes(ByteArray(size))
                assertTrue(setLastModified(mtime))
            }

        // keep.bin is the OLDEST file: without protection it would be evicted first.
        val keep = file("keep.bin", 1000, 1_000_000L)
        val old = file("old.bin", 1000, 2_000_000L)
        val mid = file("mid.bin", 1000, 3_000_000L)
        val zip = file("arch.zip", 1000, 500_000L) // oldest mtime, but .zip sorts last
        val part = file("pending.part", 5000, 4_000_000L) // excluded from accounting & eviction

        invokeTrimCacheDir(dir, maxBytes = 2000L, keepFile = keep)

        assertTrue(keep.exists())
        assertFalse(old.exists())
        assertFalse(mid.exists())
        assertFalse(zip.exists()) // evicted only after all non-zip candidates
        assertTrue(part.exists())

        // When non-zip eviction already satisfies the 75% target, .zip files survive.
        val dir2 = tmp.newFolder("trim2")
        fun file2(name: String, size: Int, mtime: Long): File =
            File(dir2, name).apply {
                writeBytes(ByteArray(size))
                assertTrue(setLastModified(mtime))
            }
        val a = file2("a.bin", 1000, 1_000_000L)
        val b = file2("b.bin", 1000, 2_000_000L)
        val keep2 = file2("keep2.bin", 500, 3_000_000L)
        val zip2 = file2("z.zip", 500, 500_000L)
        invokeTrimCacheDir(dir2, maxBytes = 2000L, keepFile = keep2)
        assertFalse(a.exists())
        assertFalse(b.exists())
        assertTrue(keep2.exists())
        assertTrue(zip2.exists())

        // Under the limit: nothing is touched.
        val dir3 = tmp.newFolder("trim3")
        val small = File(dir3, "small.bin").apply { writeBytes(ByteArray(100)) }
        invokeTrimCacheDir(dir3, maxBytes = 1000L, keepFile = null)
        assertTrue(small.exists())
    }

    // ------------------------------------------------------------------------------------------
    // 4. Audio header probing: WAV chunk walking, big ID3v2 skip, truncated-input degradation
    // ------------------------------------------------------------------------------------------

    @Test
    fun `probeWavQuickMeta skips JUNK and bext chunks to find fmt and data`() {
        val withJunk = wavBytes(withPrefixChunks = true, dataLen = 176_400)
        val plain = wavBytes(withPrefixChunks = false, dataLen = 176_400)
        val zipBytes =
            realZipBytes { zos ->
                putStored(zos, "track.wav", withJunk)
                putStored(zos, "plain.wav", plain)
            }
        val url = tempZipUrl("wav.zip", zipBytes)
        val index = reader.loadIndex(url)

        // 176400 data bytes @ 176400 B/s -> exactly 1000 ms, 44100 Hz, 1411 kbps.
        val expected = Triple(1000L, 44100, 1411)
        assertEquals(expected, reader.probeWavQuickMeta(url, index.findEntry("track.wav")!!))
        assertEquals(expected, reader.probeWavQuickMeta(url, index.findEntry("plain.wav")!!))

        // probeAudioMeta takes the WAV fast path and never consults the tag parser.
        val parser = mockk<WebDavMetadataParser>()
        val meta = reader.probeAudioMeta(url, index.findEntry("track.wav")!!, "zip://track.wav", parser)!!
        assertEquals("WAV", meta.format)
        assertEquals(1000L, meta.durationMs)
        assertEquals(44100, meta.sampleRateHz)
        assertEquals(1411, meta.bitrateKbps)
        assertEquals("track", meta.title)
        verify(exactly = 0) { parser.parseTags(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `probeAudioMeta skips oversized ID3v2 and feeds the real audio frame to the parser`() {
        val id3Body = 200_000 // syncsafe-encoded body larger than the 128 KB head window
        val id3Size = 10 + id3Body
        val audio =
            byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) +
                ByteArray(4092) { (it % 251).toByte() }
        val mp3 =
            "ID3".toByteArray() + byteArrayOf(4, 0, 0) + syncsafe(id3Body) +
                ByteArray(id3Body) + audio
        val zipBytes = realZipBytes { zos -> putStored(zos, "big.mp3", mp3) }
        val url = tempZipUrl("id3.zip", zipBytes)
        val entry = reader.loadIndex(url).findEntry("big.mp3")!!

        val parser = mockk<WebDavMetadataParser>()
        val headSlot = slot<ByteArray>()
        val audioSlot = slot<ByteArray>()
        every {
            parser.parseTags(any(), capture(headSlot), any(), any(), capture(audioSlot), any())
        } returns WebDavParsedMetadata(title = "t", artist = "", album = "", durationMs = 5000L)

        val meta = reader.probeAudioMeta(url, entry, ZipUrl.build(url, entry.path), parser)!!
        assertEquals(5000L, meta.durationMs)
        verify(exactly = 1) { parser.parseTags(any(), any(), any(), any(), any(), any()) }

        assertEquals(131_072, headSlot.captured.size)
        assertArrayEquals("ID3".toByteArray(), headSlot.captured.copyOfRange(0, 3))
        // audioHead must start exactly at byte id3Size, i.e. the first real MPEG frame.
        assertArrayEquals(audio, audioSlot.captured)
    }

    @Test
    fun `truncated and invalid inputs degrade safely without throwing`() {
        // RIFF header only (< 44 bytes), a JUNK chunk claiming bytes beyond EOF, and non-RIFF data.
        val tiny = "RIFF".toByteArray() + ByteArray(4) + "WAVE".toByteArray()
        val noFmt =
            "RIFF".toByteArray() + ByteArray(4) + "WAVE".toByteArray() +
                "JUNK".toByteArray() + le32(5000) + ByteArray(40)
        val zipBytes =
            realZipBytes { zos ->
                putStored(zos, "tiny.wav", tiny)
                putStored(zos, "nofmt.wav", noFmt)
                putStored(zos, "notriff.wav", ByteArray(64))
                putStored(zos, "dir/", ByteArray(0))
            }
        val url = tempZipUrl("broken.zip", zipBytes)
        val index = reader.loadIndex(url)
        assertNull(reader.probeWavQuickMeta(url, index.findEntry("tiny.wav")!!))
        assertNull(reader.probeWavQuickMeta(url, index.findEntry("nofmt.wav")!!))
        assertNull(reader.probeWavQuickMeta(url, index.findEntry("notriff.wav")!!))

        // Directory / out-of-range guards return null instead of doing I/O.
        assertNull(reader.readEntryHead(url, index.findEntry("dir/")!!))
        val tinyEntry = index.findEntry("tiny.wav")!!
        assertNull(reader.readEntrySlice(url, tinyEntry, tinyEntry.uncompressedSize, 16))

        // STORE entry whose declared uncompressed size exceeds the actual payload:
        // readEntryHead must return the partial bytes, probeWavQuickMeta must bail out.
        val cutZip =
            buildRawZip(
                listOf(
                    RawSpec(
                        "cut.wav".toByteArray(),
                        ByteArray(10) { it.toByte() },
                        declaredUncompressedSize = 1000L,
                    )
                )
            )
        val cutUrl = tempZipUrl("cut.zip", cutZip)
        val cutEntry = reader.loadIndex(cutUrl).findEntry("cut.wav")!!
        assertArrayEquals(ByteArray(10) { it.toByte() }, reader.readEntryHead(cutUrl, cutEntry))
        assertNull(reader.probeWavQuickMeta(cutUrl, cutEntry))

        // Files smaller than the EOCD are rejected with IOException.
        val tooSmall = tempZipUrl("tiny.zip", ByteArray(5))
        assertThrows(IOException::class.java) { reader.loadIndex(tooSmall) }
    }

    // ------------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------------

    private class RawSpec(
        val nameBytes: ByteArray,
        val content: ByteArray,
        val method: Int = 0,
        val flags: Int = 0,
        val cdExtra: ByteArray = ByteArray(0),
        val declaredUncompressedSize: Long? = null,
    )

    /** Hand-builds a minimal but spec-correct ZIP (local headers + central directory + EOCD). */
    private fun buildRawZip(specs: List<RawSpec>, comment: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun u32(v: Long) {
            for (i in 0..3) out.write(((v ushr (8 * i)) and 0xFF).toInt())
        }

        val offsets = mutableListOf<Long>()
        val crcs = mutableListOf<Long>()
        val payloads = mutableListOf<ByteArray>()
        for (s in specs) {
            val crc = CRC32().apply { update(s.content) }.value
            val payload = if (s.method == 8) deflateRaw(s.content) else s.content
            offsets += out.size().toLong()
            crcs += crc
            payloads += payload
            u32(0x04034b50L) // local header
            u16(20); u16(s.flags); u16(s.method); u16(0); u16(0x21)
            u32(crc); u32(payload.size.toLong())
            u32(s.declaredUncompressedSize ?: s.content.size.toLong())
            u16(s.nameBytes.size); u16(0)
            out.write(s.nameBytes)
            out.write(payload)
        }
        val cdStart = out.size().toLong()
        for ((i, s) in specs.withIndex()) {
            u32(0x02014b50L) // central directory record
            u16(20); u16(20); u16(s.flags); u16(s.method); u16(0); u16(0x21)
            u32(crcs[i]); u32(payloads[i].size.toLong())
            u32(s.declaredUncompressedSize ?: s.content.size.toLong())
            u16(s.nameBytes.size); u16(s.cdExtra.size); u16(0)
            u16(0); u16(0); u32(0); u32(offsets[i])
            out.write(s.nameBytes)
            out.write(s.cdExtra)
        }
        val cdSize = out.size().toLong() - cdStart
        val commentBytes = comment.toByteArray(StandardCharsets.UTF_8)
        u32(0x06054b50L) // EOCD
        u16(0); u16(0); u16(specs.size); u16(specs.size)
        u32(cdSize); u32(cdStart); u16(commentBytes.size)
        out.write(commentBytes)
        return out.toByteArray()
    }

    /** Info-ZIP Unicode Path Extra Field (0x7075): version=1, NameCRC32, UTF-8 name. */
    private fun unicodePathExtra(
        nameBytes: ByteArray,
        utf8Name: String,
        crcOverride: Long? = null,
    ): ByteArray {
        val utf8 = utf8Name.toByteArray(StandardCharsets.UTF_8)
        val crc = crcOverride ?: CRC32().apply { update(nameBytes) }.value
        val dataSize = 5 + utf8.size
        val bb = ByteBuffer.allocate(4 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0x7075.toShort())
        bb.putShort(dataSize.toShort())
        bb.put(1)
        bb.putInt(crc.toInt())
        bb.put(utf8)
        return bb.array()
    }

    private fun deflateRaw(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(data)
        deflater.finish()
        val buf = ByteArray(4096)
        val out = ByteArrayOutputStream()
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun realZipBytes(block: (ZipOutputStream) -> Unit): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use(block)
        return bos.toByteArray()
    }

    private fun putStored(zos: ZipOutputStream, name: String, data: ByteArray) {
        val entry = ZipEntry(name)
        entry.method = ZipEntry.STORED
        entry.size = data.size.toLong()
        entry.compressedSize = data.size.toLong()
        entry.crc = CRC32().apply { update(data) }.value
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun putDeflated(zos: ZipOutputStream, name: String, data: ByteArray) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(data)
        zos.closeEntry()
    }

    private fun tempZipUrl(name: String, bytes: ByteArray): String {
        val file = tmp.newFile(name)
        file.writeBytes(bytes)
        return "file://" + file.absolutePath.replace('\\', '/')
    }

    private fun le32(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    /** PCM 44100 Hz / 16-bit / stereo WAV, optionally prefixed with JUNK(28) + bext(100) chunks. */
    private fun wavBytes(withPrefixChunks: Boolean, dataLen: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun fourCc(s: String) = out.write(s.toByteArray(StandardCharsets.US_ASCII))
        fun le16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        fun leI32(v: Int) = out.write(le32(v))

        val prefix = if (withPrefixChunks) (8 + 28) + (8 + 100) else 0
        fourCc("RIFF"); leI32(4 + prefix + (8 + 16) + (8 + dataLen)); fourCc("WAVE")
        if (withPrefixChunks) {
            fourCc("JUNK"); leI32(28); out.write(ByteArray(28))
            fourCc("bext"); leI32(100); out.write(ByteArray(100))
        }
        fourCc("fmt "); leI32(16)
        le16(1) // PCM
        le16(2) // channels
        leI32(44100) // sample rate
        leI32(176400) // byte rate
        le16(4) // block align
        le16(16) // bits per sample
        fourCc("data"); leI32(dataLen); out.write(ByteArray(dataLen))
        return out.toByteArray()
    }

    private fun syncsafe(v: Int): ByteArray =
        byteArrayOf(
            ((v shr 21) and 0x7F).toByte(),
            ((v shr 14) and 0x7F).toByte(),
            ((v shr 7) and 0x7F).toByte(),
            (v and 0x7F).toByte(),
        )

    private fun invokeTrimCacheDir(dir: File, maxBytes: Long, keepFile: File?) {
        val method =
            RemoteZipReader::class.java.getDeclaredMethod(
                "trimCacheDir",
                File::class.java,
                java.lang.Long.TYPE,
                File::class.java,
            )
        method.isAccessible = true
        method.invoke(reader, dir, maxBytes, keepFile)
    }
}
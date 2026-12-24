/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * SmbClientLogicTest.kt is part of Auxio.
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

package org.oxycblt.auxio.webdav.smb

import android.net.Uri
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2Packet
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.zip.ZipUrl

/** 纯 JVM 单测：SMB 配置/凭据/路径降级、错误映射、扫描分类与压缩包包装边界。 */
class SmbClientLogicTest {

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun currentConfig_trimsFieldsAndHonorsShareOverride() {
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.smbHost } returns "  192.168.1.10  "
        every { settings.smbPort } returns 4455
        every { settings.smbShare } returns " 音声库 "
        every { settings.smbUsername } returns "  nas-user  "
        every { settings.smbPassword } returns " p@ss word "
        every { settings.smbDomain } returns "  WORKGROUP  "
        every { settings.smbGuest } returns false
        val client = SmbClient(settings, registerAsGlobal = false)

        val default = client.currentConfig()
        assertEquals("192.168.1.10", default.host)
        assertEquals(4455, default.port)
        assertEquals("音声库", default.share)
        assertEquals("nas-user", default.username)
        assertEquals(" p@ss word ", default.password)
        assertEquals("WORKGROUP", default.domain)
        assertFalse(default.guest)

        val overridden = client.currentConfig("  特别共享  ")
        assertEquals("特别共享", overridden.share)
        assertEquals("192.168.1.10", overridden.host)

        assertEquals("音声库", client.currentConfig("   ").share)

        every { settings.smbGuest } returns true
        assertTrue(client.currentConfig().guest)
    }

    @Test
    fun emptyOrInvalidRelativePaths_shortCircuitWithoutConnecting() {
        val client = SmbClient(mockk<WebDavSettings>(relaxed = true), registerAsGlobal = false)

        assertArrayEquals(ByteArray(0), client.readRange("share", "a.flac", -1L, 10))
        assertArrayEquals(ByteArray(0), client.readRange("share", "a.flac", 0L, 0))
        assertArrayEquals(ByteArray(0), client.readRange("share", "/", 0L, 10))
        assertNull(client.readAllBytes("share", "///", 1024))
        assertFalse(client.fileExists("share", "\\"))
        assertEquals(404 to null, client.readTextBounded("share", "", 1024))
        assertThrows(IOException::class.java) {
            client.copyToFile("share", "/", File("unused.bin"))
        }
        assertThrows(IOException::class.java) {
            client.writeBytes("share", "", byteArrayOf(1, 2, 3))
        }
    }

    @Test
    fun blankHostOrShare_rejectedBeforeOpeningConnection() {
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.smbHost } returns "   "
        every { settings.smbShare } returns "Music"
        val client = SmbClient(settings, registerAsGlobal = false)

        val hostError =
            assertThrows(IllegalArgumentException::class.java) { client.listDirectory("") }
        assertEquals("SMB 服务器地址不能为空", hostError.message)

        every { settings.smbHost } returns "192.168.1.10"
        every { settings.smbShare } returns "  "
        val shareError =
            assertThrows(IllegalArgumentException::class.java) { client.listDirectory("") }
        assertEquals("SMB 共享名不能为空", shareError.message)

        val fileError =
            assertThrows(IllegalArgumentException::class.java) {
                client.fileExists("  ", "a.flac")
            }
        assertEquals("SMB 共享名不能为空", fileError.message)
    }

    @Test
    fun shouldResetConnection_coversRemainingResetStatusesAndTransportErrors() {
        fun api(status: NtStatus) =
            SMBApiException(status.value, SMB2Packet().header.message, status.name, null)

        assertTrue(SmbClient.shouldResetConnection(api(NtStatus.STATUS_NETWORK_NAME_DELETED)))
        assertTrue(SmbClient.shouldResetConnection(api(NtStatus.STATUS_CONNECTION_DISCONNECTED)))
        assertTrue(SmbClient.shouldResetConnection(api(NtStatus.STATUS_FILE_CLOSED)))
        assertTrue(SmbClient.shouldResetConnection(api(NtStatus.STATUS_NETWORK_SESSION_EXPIRED)))
        assertFalse(SmbClient.shouldResetConnection(api(NtStatus.STATUS_ACCESS_DENIED)))
        assertFalse(SmbClient.shouldResetConnection(api(NtStatus.STATUS_OBJECT_NAME_COLLISION)))
        assertTrue(SmbClient.shouldResetConnection(mockk<TransportException>(relaxed = true)))
    }

    @Test
    fun isIgnoredEntryName_caseInsensitiveSystemJunkButKeepsNormalDotfiles() {
        assertTrue(SmbClient.isIgnoredEntryName("System Volume Information"))
        assertTrue(SmbClient.isIgnoredEntryName("SYSTEM VOLUME INFORMATION"))
        assertTrue(SmbClient.isIgnoredEntryName("@EADIR"))
        assertTrue(SmbClient.isIgnoredEntryName("#RECYCLE"))
        assertTrue(SmbClient.isIgnoredEntryName(".Trash"))
        assertTrue(SmbClient.isIgnoredEntryName(".trash-1000"))

        assertFalse(SmbClient.isIgnoredEntryName(".hidden"))
        assertFalse(SmbClient.isIgnoredEntryName(".nomedia"))
        assertFalse(SmbClient.isIgnoredEntryName("特典 说明.txt"))
    }

    @Test
    fun scanner_classifiesAudioCoverExtrasAndSkipsHiddenUnknownFiles() {
        mockUriParsing()
        val scanner =
            scannerWith(
                "" to
                    listOf(
                        SmbEntry("01 序章.flac", false, 100L, 1000L),
                        SmbEntry("cover.png", false, 200L, 1000L),
                        SmbEntry("illust.webp", false, 300L, 1000L),
                        SmbEntry("booklet.PDF", false, 400L, 1000L),
                        SmbEntry("pv.MKV", false, 500L, 1000L),
                        SmbEntry("lyrics.txt", false, 600L, 1000L),
                        SmbEntry(".hidden", false, 10L, 1000L),
                        SmbEntry(".nomedia", false, 0L, 1000L),
                        SmbEntry("notes.md", false, 10L, 1000L),
                        SmbEntry("subtitle.srt", false, 10L, 1000L),
                    )
            )

        val result = runBlocking { scanner.scan("音声库", "/") }

        assertFalse(result.truncated)
        val audio = result.files.single()
        assertEquals("01 序章.flac", audio.name)
        assertEquals("/01 序章.flac", audio.path)
        assertEquals("smb:100:1000", audio.etag)
        assertEquals(SmbUrl.buildFileUrl("音声库", "cover.png"), audio.coverUrl)
        assertEquals("smb:200:1000", audio.coverStamp)
        assertEquals(
            listOf(
                "booklet.PDF" to ExtraMediaItem.MediaType.PDF,
                "pv.MKV" to ExtraMediaItem.MediaType.VIDEO,
                "lyrics.txt" to ExtraMediaItem.MediaType.TXT,
                "illust.webp" to ExtraMediaItem.MediaType.IMAGE,
            ),
            audio.extraMedia.map { it.name to it.type },
        )
        assertEquals(
            SmbUrl.buildFileUrl("音声库", "booklet.PDF"),
            audio.extraMedia.first().uri.toString(),
        )
    }

    @Test
    fun scanner_coverSelectionPrefersCoverJpgOverFolderAndArbitraryImages() {
        mockUriParsing()
        val scanner =
            scannerWith(
                "" to
                    listOf(
                        SmbEntry("01.mp3", false, 100L, 1000L),
                        SmbEntry("zzz.webp", false, 150L, 1000L),
                        SmbEntry("folder.jpeg", false, 200L, 1000L),
                        SmbEntry("cover.jpg", false, 300L, 1000L),
                        SmbEntry("front.png", false, 400L, 1000L),
                    )
            )

        val audio = runBlocking { scanner.scan("Media", "/") }.files.single()

        assertEquals(SmbUrl.buildFileUrl("Media", "cover.jpg"), audio.coverUrl)
        assertEquals("smb:300:1000", audio.coverStamp)
        assertEquals(listOf("zzz.webp"), audio.extraMedia.map { it.name })
    }

    @Test
    fun scanner_inheritsAncestorCoverIntoAudioSubdirectory() {
        mockUriParsing()
        val scanner =
            scannerWith(
                "" to listOf(SmbEntry("RJ123456 作品", true, 0L, 0L)),
                "RJ123456 作品" to
                    listOf(
                        SmbEntry("cover.jpg", false, 300L, 500L),
                        SmbEntry("CD1", true, 0L, 0L),
                    ),
                "RJ123456 作品/CD1" to listOf(SmbEntry("01.flac", false, 100L, 1000L)),
            )

        val audio = runBlocking { scanner.scan("Share", "/") }.files.single()

        assertEquals("/RJ123456 作品/CD1/01.flac", audio.path)
        assertEquals(
            SmbUrl.buildFileUrl("Share", "RJ123456 作品/cover.jpg"),
            audio.coverUrl,
        )
        assertEquals("smb:300:500", audio.coverStamp)
    }

    @Test
    fun scanner_orphanExtrasFromBonusSubdirAttachToOwnerAlbum() {
        mockUriParsing()
        val scanner =
            scannerWith(
                "" to listOf(SmbEntry("RJ123456 作品", true, 0L, 0L)),
                "RJ123456 作品" to
                    listOf(
                        SmbEntry("01.flac", false, 100L, 1000L),
                        SmbEntry("特典", true, 0L, 0L),
                    ),
                "RJ123456 作品/特典" to
                    listOf(
                        SmbEntry("bonus.pdf", false, 400L, 1000L),
                        SmbEntry("scan.jpg", false, 300L, 1000L),
                    ),
            )

        val audio = runBlocking { scanner.scan("Share", "/") }.files.single()

        assertEquals(listOf("bonus.pdf", "scan.jpg"), audio.extraMedia.map { it.name })
        assertEquals(
            listOf(ExtraMediaItem.MediaType.PDF, ExtraMediaItem.MediaType.IMAGE),
            audio.extraMedia.map { it.type },
        )
        assertEquals(listOf("特典", "特典"), audio.extraMedia.map { it.parentDirName })
    }

    @Test
    fun scanner_zipCountsAsAudioAndSkipsSiblingExtrasWithoutRjCode() {
        mockUriParsing()
        val scanner =
            scannerWith(
                "" to
                    listOf(
                        SmbEntry("pack.zip", false, 1000L, 1000L),
                        SmbEntry("01.flac", false, 100L, 1000L),
                        SmbEntry("booklet.pdf", false, 50L, 1000L),
                    )
            )

        val files = runBlocking { scanner.scan("Media", "/") }.files

        assertEquals(listOf("pack.zip", "01.flac"), files.map { it.name })
        assertTrue(files.first { it.name == "pack.zip" }.extraMedia.isEmpty())
        assertEquals(
            listOf("booklet.pdf"),
            files.first { it.name == "01.flac" }.extraMedia.map { it.name },
        )
        assertEquals("Media", SmbUrl.extractShare(files.first().url))
    }

    @Test
    fun scanner_preservesChineseJapaneseSpacesHashAndQuestionMarkInPaths() {
        mockUriParsing()
        val scanner =
            scannerWith(
                "日本語 フォルダ/#Special?" to
                    listOf(SmbEntry("01 序章 #1?.flac", false, 123L, 2000L))
            )

        val audio =
            runBlocking { scanner.scan("  音声库 #1?  ", "\\日本語 フォルダ\\#Special?\\") }
                .files
                .single()

        assertEquals("音声库 #1?", SmbUrl.extractShare(audio.url))
        assertEquals(
            "/日本語 フォルダ/#Special?/01 序章 #1?.flac",
            SmbUrl.extractRelativePath(audio.url),
        )
        assertEquals(
            "日本語 フォルダ\\#Special?\\01 序章 #1?.flac",
            SmbUrl.toSmbPath(SmbUrl.extractRelativePath(audio.url)),
        )
        assertEquals("/01 序章 #1?.flac", audio.path)
        assertEquals("smb:123:2000", audio.etag)
    }

    @Test
    fun zipUrl_wrapsSmbArchiveAndUnwrapsNestedLayers() {
        val smbUrl = SmbUrl.buildFileUrl("音声库 #1?", "RJ123456/アーカイブ 作品.zip")
        val zipUrl = ZipUrl.build(smbUrl, "有 水声/01 #1?.mp3")

        assertTrue(SmbUrl.isSmbUrl(smbUrl))
        assertTrue(ZipUrl.isZipUrl(zipUrl))
        assertFalse(SmbUrl.isSmbUrl(zipUrl))
        assertEquals(smbUrl, ZipUrl.extractArchiveUrl(zipUrl))
        assertEquals("有 水声/01 #1?.mp3", ZipUrl.extractEntryPath(zipUrl))
        val rootArchive = ZipUrl.extractRootArchiveUrl(zipUrl)!!
        assertEquals("音声库 #1?", SmbUrl.extractShare(rootArchive))
        assertEquals("/RJ123456/アーカイブ 作品.zip", SmbUrl.extractRelativePath(rootArchive))

        val nested = ZipUrl.build(ZipUrl.build(smbUrl, "MP3.zip"), "有水声/01.mp3")
        assertEquals(smbUrl, ZipUrl.extractRootArchiveUrl(nested))
        assertEquals("MP3/有水声/01.mp3", ZipUrl.extractFullNestedPath(nested))
        assertTrue(ZipUrl.isZipFileName("RJ123456 作品.ZIP"))
        assertFalse(ZipUrl.isZipFileName("cover.jpg"))
    }

    @Test
    fun scanner_rejectsBlankShareNameBeforeListing() {
        val client = mockk<SmbClient>(relaxed = true)
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { SmbScanner(client).scan("  /\\  ", "/") }
            }
        assertEquals("SMB 共享名不能为空", error.message)
    }

    private fun mockUriParsing() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers
            {
                val raw = firstArg<String>()
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
            }
    }

    private fun scannerWith(vararg dirs: Pair<String, List<SmbEntry>>): SmbScanner {
        val client = mockk<SmbClient>(relaxed = true)
        val dirMap = dirs.toMap()
        every { client.listDirectory(any(), isNull()) } answers
            {
                dirMap[firstArg()] ?: emptyList()
            }
        return SmbScanner(client)
    }
}

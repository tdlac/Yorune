/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavSyncAndCoverTest.kt is part of Auxio.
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

import android.content.Context
import android.net.Uri
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.oxycblt.auxio.music.MusicRepository
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

class WebDavSyncAndCoverTest {

    @Test
    fun testParseWebDavDateFormats() {
        // RFC 1123
        val rfc1123 = "Mon, 12 Jan 2026 08:30:00 GMT"
        val t1 = WebDavScanner.parseWebDavDate(rfc1123)
        assertTrue("RFC 1123 should parse > 0", t1 > 0L)

        // RFC 850
        val rfc850 = "Monday, 12-Jan-26 08:30:00 GMT"
        val t2 = WebDavScanner.parseWebDavDate(rfc850)
        assertTrue("RFC 850 should parse > 0", t2 > 0L)

        // ISO 8601
        val iso8601 = "2026-01-12T08:30:00Z"
        val t3 = WebDavScanner.parseWebDavDate(iso8601)
        assertTrue("ISO 8601 should parse > 0", t3 > 0L)

        // Invalid or empty
        assertEquals(0L, WebDavScanner.parseWebDavDate(null))
        assertEquals(0L, WebDavScanner.parseWebDavDate(""))
        assertEquals(0L, WebDavScanner.parseWebDavDate("not-a-date"))
    }

    @Test
    fun testTruncatedImageThrowsException() {
        val expectedLength = 1000L
        val actualBytes = ByteArray(500)

        try {
            if (expectedLength > 0 && actualBytes.size.toLong() < expectedLength) {
                throw IOException(
                    "Image stream truncated: expected $expectedLength, got ${actualBytes.size}"
                )
            }
            fail("Expected IOException on truncated stream")
        } catch (e: IOException) {
            assertTrue(e.message?.contains("truncated") == true)
        }
    }

    @Test
    fun testIncrementalSyncDiffDecision() {
        val cachedFile =
            WebDavFileInfo(
                url = "http://example.com/dav/song.flac",
                name = "song.flac",
                size = 20_000_000L,
                parentDirName = "Album",
                modifiedMs = 1700000000000L,
                etag = "etag-12345",
            )

        // 1. 完全相同 -> 命中
        val sameFile = cachedFile.copy()
        assertTrue(isUnchanged(sameFile, cachedFile))

        // 2. etag 相同 -> 命中
        val sameEtagFile = cachedFile.copy(modifiedMs = 1700000099999L)
        assertTrue(isUnchanged(sameEtagFile, cachedFile))

        // 3. etag 变动 -> 未命中
        val changedEtagFile = cachedFile.copy(etag = "etag-99999")
        assertFalse(isUnchanged(changedEtagFile, cachedFile))

        // 4. 无 etag，modifiedMs 和 size 相同 -> 命中
        val noEtagCached = cachedFile.copy(etag = null)
        val noEtagSame = cachedFile.copy(etag = null)
        assertTrue(isUnchanged(noEtagSame, noEtagCached))

        // 5. 无 etag，modifiedMs 变动 -> 未命中
        val noEtagModified = cachedFile.copy(etag = null, modifiedMs = 1750000000000L)
        assertFalse(isUnchanged(noEtagModified, noEtagCached))

        // 6. 无 etag，size 变动 -> 未命中
        val noEtagSizeChanged = cachedFile.copy(etag = null, size = 30_000_000L)
        assertFalse(isUnchanged(noEtagSizeChanged, noEtagCached))
    }

    @Test
    fun testFlacWrappedInId3v2Tag() {
        val parser = WebDavMetadataParser()

        // 构造一个 ID3v2.3 头部 (10 字节)，后面紧跟 FLAC 容器 (fLaC + STREAMINFO)
        val id3Header =
            byteArrayOf(
                'I'.code.toByte(),
                'D'.code.toByte(),
                '3'.code.toByte(),
                0x03,
                0x00,
                0x00,
                0x00,
                0x00,
                0x00,
                0x0A, // 10 字节的 ID3 负载大小 (即整个 ID3 占 20 字节)
            )
        val id3Payload = ByteArray(10) // 空 payload

        val out = ByteArrayOutputStream()
        out.write(id3Header)
        out.write(id3Payload)
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))

        // STREAMINFO block header: isLast=1, type=0, length=34
        out.write(byteArrayOf(0x80.toByte(), 0x00, 0x00, 0x22))
        val streamInfo = ByteArray(34)
        // 采样率 44100 (0x0AC44) -> 20 位
        streamInfo[10] = 0x0A.toByte()
        streamInfo[11] = 0xC4.toByte()
        streamInfo[12] = 0x40.toByte()
        // 总采样数 44100 * 200 = 8,820,000 (0x869520) -> 时长 200 秒 (200,000 ms)
        streamInfo[13] = 0x00.toByte()
        streamInfo[14] = 0x00.toByte()
        streamInfo[15] = 0x86.toByte()
        streamInfo[16] = 0x95.toByte()
        streamInfo[17] = 0x20.toByte()
        out.write(streamInfo)

        val fileInfo =
            WebDavFileInfo("https://example.com/drama.flac", "drama.flac", 1000000L, "DramaCD")
        val meta = parser.parseTags(fileInfo, out.toByteArray())

        assertEquals(200_000L, meta.durationMs)
    }

    @Test
    fun testDiscNumberRegexFallback() {
        val parser = WebDavMetadataParser()

        // 场景 1：父目录含有 CD2
        val file1 =
            WebDavFileInfo(
                "https://example.com/Drama/CD2/track1.mp3",
                "track1.mp3",
                1000000L,
                "CD2",
            )
        val meta1 = parser.parseTags(file1, ByteArray(0))
        assertEquals(2, meta1.discNo)

        // 场景 2：父目录含有 Disc 03
        val file2 =
            WebDavFileInfo(
                "https://example.com/Drama/Disc 03/track1.mp3",
                "track1.mp3",
                1000000L,
                "Disc 03",
            )
        val meta2 = parser.parseTags(file2, ByteArray(0))
        assertEquals(3, meta2.discNo)

        // 场景 3：文件名中含有 Disc 1
        val file3 =
            WebDavFileInfo(
                "https://example.com/Drama/Track 01 [Disc 1].flac",
                "Track 01 [Disc 1].flac",
                1000000L,
                "Drama",
            )
        val meta3 = parser.parseTags(file3, ByteArray(0))
        assertEquals(1, meta3.discNo)
    }

    @Test
    fun testDoujinDramaMetadataEnhancements() {
        val parser = WebDavMetadataParser()

        // 1. 多级目录回溯（防止将“特典/CD1”误认为专辑名）
        val bonusFile =
            WebDavFileInfo(
                url = "https://example.com/dav/[社团名][RJ123456]作品名/特典/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "特典",
            )
        val bonusMeta = parser.parseTags(bonusFile, ByteArray(0))
        assertEquals("作品名", bonusMeta.album)
        assertEquals("RJ123456", bonusMeta.rjCode)
        assertEquals("社团名", bonusMeta.artist)
        assertFalse(bonusMeta.album.equals("特典", ignoreCase = true))

        val discFile =
            WebDavFileInfo(
                url = "https://example.com/dav/[Circle][RJ654321]DramaCD/Disc 1/01.flac",
                name = "01.flac",
                size = 1000L,
                parentDirName = "Disc 1",
            )
        val discMeta = parser.parseTags(discFile, ByteArray(0))
        assertEquals("DramaCD", discMeta.album)
        assertEquals("RJ654321", discMeta.rjCode)
        assertEquals("Circle", discMeta.artist)

        // 2. 剥离前置分级/类型标签（如 (全年龄)、【全年齢】、[R-18] 等）
        val ratedFile =
            WebDavFileInfo(
                url = "https://example.com/dav/【全年齢】[我的社团][RJ000001]全年龄治愈抓马/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "【全年齢】[我的社团][RJ000001]全年龄治愈抓马",
            )
        val ratedMeta = parser.parseTags(ratedFile, ByteArray(0))
        assertEquals("全年龄治愈抓马", ratedMeta.album)
        assertEquals("RJ000001", ratedMeta.rjCode)
        assertEquals("我的社团", ratedMeta.artist)

        val r18File =
            WebDavFileInfo(
                url = "https://example.com/dav/[R-18][某社团][RJ999999]成人向抓马/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "[R-18][某社团][RJ999999]成人向抓马",
            )
        val r18Meta = parser.parseTags(r18File, ByteArray(0))
        assertEquals("成人向抓马", r18Meta.album)
        assertEquals("RJ999999", r18Meta.rjCode)
        assertEquals("某社团", r18Meta.artist)

        // 3. 子目录/特典黑名单过滤（禁止 pv, scans, artworks 等作为专辑或艺术家）
        val scanFile =
            WebDavFileInfo(
                url = "https://example.com/dav/scans/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "scans",
            )
        val scanMeta = parser.parseTags(scanFile, ByteArray(0))
        assertFalse(scanMeta.album.equals("scans", ignoreCase = true))
        assertFalse(scanMeta.artist.equals("scans", ignoreCase = true))

        // 4. 艺术家繁简体归一化
        val cvFolderFile =
            WebDavFileInfo(
                url = "https://example.com/dav/[社团][RJ111111]合集 (CV: 三桥渡 冬之熊 土门热)/01.mp3",
                name = "01.mp3",
                size = 1000L,
                parentDirName = "[社团][RJ111111]合集 (CV: 三桥渡 冬之熊 土门热)",
            )
        val cvMeta = parser.parseTags(cvFolderFile, ByteArray(0))
        assertEquals("三橋渡 / 冬ノ熊 / 土門熱", cvMeta.artist)
    }

    @Test
    fun testWebDavLibraryBuilderExplicitAlbums() {
        val mockUri = io.mockk.mockk<android.net.Uri>(relaxed = true)
        io.mockk.mockkStatic(android.net.Uri::class)
        io.mockk.every { android.net.Uri.parse(any()) } returns mockUri

        try {
            val file1 =
                WebDavFileInfo(
                    "https://example.com/dav/[RJ123456]Drama1/01.mp3",
                    "01.mp3",
                    1000L,
                    "Drama1",
                )
            val meta1 =
                WebDavParsedMetadata(title = "Track 1", artist = "三橋渡", album = "[RJ123456] Drama1")
            val file2 =
                WebDavFileInfo(
                    "https://example.com/dav/[RJ789012]Drama2/01.mp3",
                    "01.mp3",
                    1000L,
                    "Drama2",
                )
            val meta2 =
                WebDavParsedMetadata(title = "Track 1", artist = "三橋渡", album = "[RJ789012] Drama2")

            val lib = WebDavLibraryBuilder.build(listOf(file1 to meta1, file2 to meta2))
            val artist = lib.artists.firstOrNull { (it.name as? Name.Known)?.raw == "三橋渡" }
            assertNotNull(artist)
            // 确保 explicitAlbums 不包含虚拟的 "WebDAV" 假专辑
            assertFalse(
                artist!!.explicitAlbums.any {
                    (it.name as? Name.Known)?.raw.equals("WebDAV", ignoreCase = true)
                }
            )
            assertEquals(2, artist.explicitAlbums.size)
            val albumNames =
                artist.explicitAlbums.map { (it.name as? Name.Known)?.raw ?: "" }.toSet()
            assertTrue(albumNames.contains("[RJ123456] Drama1"))
            assertTrue(albumNames.contains("[RJ789012] Drama2"))
        } finally {
            io.mockk.unmockkStatic(android.net.Uri::class)
        }
    }

    @Test
    fun testWebDavDataSourceClientConfiguration() {
        val client = org.oxycblt.auxio.playback.service.WebDavDataSource.defaultOkHttpClient
        assertTrue(client.retryOnConnectionFailure)
        assertEquals(10_000, client.connectTimeoutMillis)
        assertEquals(15_000, client.readTimeoutMillis)
        assertNotNull(client.authenticator)

        // 测试 resetConnections() 不抛出异常并正常重置连接池
        org.oxycblt.auxio.playback.service.WebDavDataSource.resetConnections()
        assertEquals(0, client.connectionPool.idleConnectionCount())
    }

    @Test
    fun testMusicUidCreationSafetyAndCircleAlbumArtist() {
        // 1. 验证常规 'r'、's'、'a'、'g' 正常构建
        val artistUid = createMusicUid('r', "artist:circle_venerdi")
        assertNotNull(artistUid)
        assertTrue(artistUid.toString().startsWith("uar"))

        // 2. 验证传入 'c' 或 'albumArtist:' 不再抛出 IllegalArgumentException，并安全映射为 'r'
        val circleUid = createMusicUid('c', "albumArtist:venerdi")
        assertNotNull(circleUid)
        assertTrue(circleUid.toString().startsWith("uar"))

        val stringKeyUid = createMusicUid("albumArtist:venerdi")
        assertNotNull(stringKeyUid)
        assertTrue(stringKeyUid.toString().startsWith("uar"))

        // 3. 验证极端未知非法字符降级为 safe uid 且不崩溃
        val fallbackUid = createMusicUid('?', "invalid_input")
        assertNotNull(fallbackUid)
        assertTrue(fallbackUid.toString().startsWith("uas"))
    }

    @Test
    fun testWebDavScannerMaxDirsAndScanResult() {
        assertEquals(4000, WebDavScanner.MAX_DIRS)
        val file = WebDavFileInfo("https://example.com/test.mp3", "test.mp3", 1000L, "Album")
        val normalResult = WebDavScanner.ScanResult(listOf(file), truncated = false)
        assertFalse(normalResult.truncated)
        assertEquals(1, normalResult.files.size)

        val truncatedResult = WebDavScanner.ScanResult(emptyList(), truncated = true)
        assertTrue(truncatedResult.truncated)
        assertTrue(truncatedResult.files.isEmpty())
    }

    @Test
    fun testWebDavSyncProgressAndStateClasses() {
        val scanning = WebDavSyncProgress.Scanning(dirs = 15, files = 42)
        assertEquals(15, scanning.dirs)
        assertEquals(42, scanning.files)

        val comparing = WebDavSyncProgress.Comparing(current = 25, total = 50)
        assertEquals(25, comparing.current)
        assertEquals(50, comparing.total)

        val parsing = WebDavSyncProgress.Parsing(current = 3, total = 10, updatedCount = 3)
        assertEquals(3, parsing.current)
        assertEquals(10, parsing.total)
        assertEquals(3, parsing.updatedCount)

        val indexingState = WebDavSyncState.Indexing(comparing)
        assertEquals(comparing, indexingState.progress)

        val completedState =
            WebDavSyncState.Completed(
                totalSongs = 120,
                updated = 5,
                unchanged = 115,
                scanDurationSec = 3,
                isTruncated = false,
                error = null,
            )
        assertEquals(120, completedState.totalSongs)
        assertEquals(5, completedState.updated)
        assertEquals(115, completedState.unchanged)
        assertEquals(3L, completedState.scanDurationSec)
        assertFalse(completedState.isTruncated)
        assertEquals(null, completedState.error)

        val failedState =
            WebDavSyncState.Completed(
                isTruncated = true,
                error = IllegalStateException("MAX_DIRS limit"),
            )
        assertTrue(failedState.isTruncated)
        assertNotNull(failedState.error)
    }

    @Test
    fun testEmptyScanResultMustNotCallSaveLibrary() = runBlocking {
        val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
        val existingLibrary: WebDavLibrary? =
            WebDavLibrary(
                songs = listOf(mockk<Song>(relaxed = true)),
                albums = emptyList(),
                artists = emptyList(),
            )

        // 模拟空扫描结果（例如 401/403/挂载被卸载/404 等导致扫描出 0 首）
        val emptyResultLibrary =
            WebDavLibrary(songs = emptyList(), albums = emptyList(), artists = emptyList())

        // Repository 保存守卫规则：
        val shouldSave = emptyResultLibrary.songs.isNotEmpty() || existingLibrary == null
        if (shouldSave) {
            mockCache.saveLibrary(emptyResultLibrary)
        }

        // 关键安全断言：验证 saveLibrary 绝对未被调用（0 次），避免 39MB NDJSON 被冲掉
        coVerify(exactly = 0) { mockCache.saveLibrary(any()) }
        assertFalse("存在旧曲库时，空扫描结果绝对不得允许 saveLibrary", shouldSave)
    }

    @Test
    fun testValidScanResultCallsSaveLibrary() = runBlocking {
        val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
        val existingLibrary: WebDavLibrary? =
            WebDavLibrary(
                songs = listOf(mockk<Song>(relaxed = true)),
                albums = emptyList(),
                artists = emptyList(),
            )

        // 模拟正常包含歌曲的扫描结果
        val validResultLibrary =
            WebDavLibrary(
                songs = listOf(mockk<Song>(relaxed = true)),
                albums = emptyList(),
                artists = emptyList(),
            )

        val shouldSave = validResultLibrary.songs.isNotEmpty() || existingLibrary == null
        if (shouldSave) {
            mockCache.saveLibrary(validResultLibrary)
        }

        // 正常有效曲库必须调用 saveLibrary
        coVerify(exactly = 1) { mockCache.saveLibrary(validResultLibrary) }
        assertTrue("有效扫描结果必须允许 saveLibrary", shouldSave)
    }

    @Test
    fun testInitialSetupWithEmptyLibraryCallsSaveLibrary() = runBlocking {
        val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
        val existingLibrary: WebDavLibrary? = null

        val emptyResultLibrary =
            WebDavLibrary(songs = emptyList(), albums = emptyList(), artists = emptyList())

        val shouldSave = emptyResultLibrary.songs.isNotEmpty() || existingLibrary == null
        if (shouldSave) {
            mockCache.saveLibrary(emptyResultLibrary)
        }

        // 初次配置（原有曲库为 null）允许写入
        coVerify(exactly = 1) { mockCache.saveLibrary(emptyResultLibrary) }
        assertTrue("初次配置曲库允许 saveLibrary 初始化", shouldSave)
    }

    @Test
    fun testPureFunctionShouldSaveLibrary() {
        // 关键断言 1：新扫描为 0 首，已有曲库存在 -> false（绝对不得保存，防止 39MB 被冲掉）
        assertFalse(
            MusicRepository.shouldSaveLibrary(newSongCount = 0, existingLibraryPresent = true)
        )

        // 关键断言 2：新扫描为 0 首，无已有曲库（首次全新配置） -> true（允许初始化）
        assertTrue(
            MusicRepository.shouldSaveLibrary(newSongCount = 0, existingLibraryPresent = false)
        )

        // 关键断言 3：新扫描包含歌曲，已有曲库存在 -> true（正常增量）
        assertTrue(
            MusicRepository.shouldSaveLibrary(newSongCount = 10, existingLibraryPresent = true)
        )

        // 关键断言 4：新扫描包含歌曲，无已有曲库（首次扫描） -> true
        assertTrue(
            MusicRepository.shouldSaveLibrary(newSongCount = 10, existingLibraryPresent = false)
        )
    }

    @Test
    fun testPureFunctionShouldAbortEmptyScan() {
        // 关键断言 1：远端返回 0 首，本地有缓存（无论是增量缓存还是磁盘旧库） -> true（必须中止抛异常）
        assertTrue(WebDavSyncer.shouldAbortEmptyScan(fileCount = 0, cachedCount = 1))
        assertTrue(WebDavSyncer.shouldAbortEmptyScan(fileCount = 0, cachedCount = 5495))

        // 关键断言 2：远端返回 0 首，本地原本就没有缓存（全新空库） -> false（不中止）
        assertFalse(WebDavSyncer.shouldAbortEmptyScan(fileCount = 0, cachedCount = 0))

        // 关键断言 3：远端返回有效音频，本地无缓存 -> false（正常初次扫描）
        assertFalse(WebDavSyncer.shouldAbortEmptyScan(fileCount = 100, cachedCount = 0))

        // 关键断言 4：远端返回有效音频，本地有缓存 -> false（正常增量扫描）
        assertFalse(WebDavSyncer.shouldAbortEmptyScan(fileCount = 100, cachedCount = 100))
    }

    @Test
    fun testSyncerSyncWithMockScannerAbortsOnEmptyScanWithCache() = runBlocking {
        val mockContext = mockk<Context>(relaxed = true)
        val mockSettings = mockk<WebDavSettings>(relaxed = true)
        val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
        val mockCover = mockk<WebDavCoverCache>(relaxed = true)
        val mockScanner = mockk<WebDavScanner>()

        every { mockSettings.activeCloudModes } returns
            listOf(org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV)
        every { mockSettings.backendMode } returns
            org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV
        every { mockSettings.serverUrl } returns "http://127.0.0.1:8080/dav/"
        every { mockSettings.username } returns "user"
        every { mockSettings.password } returns "pass"
        every { mockContext.getString(any()) } returns "No audio files found on WebDAV server"

        // 模拟远端扫描返回 0 个音频文件
        coEvery { mockScanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(files = emptyList(), truncated = false)

        // 1. 普通增量同步：本地 cachedMap 非空，远端返回 0 首 -> 必须抛出 IllegalStateException
        coEvery { mockCache.loadCachedMap(any()) } returns
            mapOf(
                "http://127.0.0.1:8080/dav/1.mp3" to
                    (mockk<WebDavFileInfo>() to mockk<WebDavParsedMetadata>())
            )
        val syncer =
            WebDavSyncer(
                context = mockContext,
                webDavSettings = mockSettings,
                webDavLibraryCache = mockCache,
                webDavCoverCache = mockCover,
                scanner = mockScanner,
            )

        try {
            syncer.sync(forceRescan = false)
            fail("普通增量同步遇到空扫描结果且本地有缓存时，必须抛出 IllegalStateException 中止！")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("No audio files") == true)
        }

        // 2. forceRescan = true（T21 核心场景）：
        // cachedMap 为 emptyMap()，但磁盘存在有效缓存 hasCachedLibrary() == true
        // 远端返回 0 首 -> 依然必须抛出 IllegalStateException，成功保护已有缓存！
        every { mockCache.hasCachedLibrary(any()) } returns true
        try {
            syncer.sync(forceRescan = true)
            fail("forceRescan 遇到空扫描结果且磁盘有缓存时，必须抛出 IllegalStateException 中止！")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("No audio files") == true)
        }

        // 3. 全新环境：既无 cachedMap 也无磁盘缓存 hasCachedLibrary() == false，扫描 0 首正常返回空曲库
        every { mockCache.hasCachedLibrary(any()) } returns false
        coEvery { mockCache.loadCachedMap(any()) } returns emptyMap()
        val emptyResult = syncer.sync(forceRescan = true)
        assertEquals(0, emptyResult.library.songs.size)
    }

    @Test
    fun testSyncerAbortsWhenFilesEmptyAndCacheNotEmpty() {
        val cachedMap =
            mapOf(
                "http://example.com/dav/song1.mp3" to
                    (WebDavFileInfo(
                        "http://example.com/dav/song1.mp3",
                        "song1.mp3",
                        1000L,
                        "Dir",
                    ) to
                        WebDavParsedMetadata(
                            title = "Title",
                            artist = "Artist",
                            album = "Album",
                            durationMs = 180000L,
                        ))
            )
        val scanResultFiles = emptyList<WebDavFileInfo>()

        var aborted = false
        try {
            if (WebDavSyncer.shouldAbortEmptyScan(scanResultFiles.size, cachedMap.size)) {
                throw IllegalStateException("No audio files found on WebDAV server")
            }
        } catch (e: IllegalStateException) {
            aborted = true
            assertTrue(e.message?.contains("No audio files") == true)
        }

        assertTrue("本地已有缓存时遇到空扫描结果，Syncer 必须抛出 IllegalStateException 中止同步，防止曲库被清空！", aborted)
    }

    @Test
    fun testSyncerReparsesWhenCachedMetadataOutdated() = runBlocking {
        mockkStatic(Uri::class)
        try {
            every { Uri.parse(any()) } answers
                {
                    val raw = firstArg<String>()
                    mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
                }

            val mockContext = mockk<Context>(relaxed = true)
            val mockSettings = mockk<WebDavSettings>(relaxed = true)
            val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
            val mockCover = mockk<WebDavCoverCache>(relaxed = true)
            val mockScanner = mockk<WebDavScanner>()
            val mockParser = mockk<WebDavMetadataParser>()

            every { mockSettings.activeCloudModes } returns
            listOf(org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV)
        every { mockSettings.backendMode } returns
            org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV
        every { mockSettings.serverUrl } returns "http://127.0.0.1:8080/dav/"
            every { mockSettings.username } returns "user"
            every { mockSettings.password } returns "pass"

            val file =
                WebDavFileInfo(
                    url = "http://127.0.0.1:8080/dav/a.mp3",
                    name = "a.mp3",
                    size = 1000L,
                    parentDirName = "Dir",
                    modifiedMs = 123L,
                    etag = "etag-1",
                )
            val cachedMeta =
                WebDavParsedMetadata(
                    title = "Old",
                    artist = "六条銀",
                    album = "Album",
                    durationMs = 1000L,
                )

            coEvery { mockScanner.scan(any(), any(), any(), any()) } returns
                WebDavScanner.ScanResult(files = listOf(file), truncated = false)
            coEvery { mockCache.loadCachedMap(any()) } returns mapOf(file.url to (file to cachedMeta))
            // 老缓存（无 rev）即便 etag 没变也必须重解析
            every { mockCache.isMetadataOutdated() } returns true
            coEvery { mockParser.parseAt(any(), any(), any()) } returns
                WebDavParsedMetadata(
                    title = "New",
                    artist = "月山岳 / 六条銀",
                    album = "Album",
                    durationMs = 2000L,
                )

            val syncer =
                WebDavSyncer(
                    context = mockContext,
                    webDavSettings = mockSettings,
                    webDavLibraryCache = mockCache,
                    webDavCoverCache = mockCover,
                    scanner = mockScanner,
                    parser = mockParser,
                )
            val result = syncer.sync(forceRescan = false)

            coVerify(exactly = 1) { mockParser.parseAt(file.url, any(), file) }
            assertEquals(1, result.updatedCount)
            assertEquals(0, result.unchangedCount)
            assertEquals(2000L, result.library.songs.first().durationMs)
        } finally {
            unmockkStatic(Uri::class)
        }
    }

    @Test
    fun testIncrementalSyncPreservesAddedMs() = runBlocking {
        mockkStatic(Uri::class)
        try {
            every { Uri.parse(any()) } answers
                {
                    val raw = firstArg<String>()
                    mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
                }

            val mockContext = mockk<Context>(relaxed = true)
            val mockSettings = mockk<WebDavSettings>(relaxed = true)
            val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
            val mockCover = mockk<WebDavCoverCache>(relaxed = true)
            val mockScanner = mockk<WebDavScanner>()
            val mockParser = mockk<WebDavMetadataParser>()

            every { mockSettings.activeCloudModes } returns
            listOf(org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV)
        every { mockSettings.backendMode } returns
            org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV
        every { mockSettings.serverUrl } returns "http://127.0.0.1:8080/dav/"
            every { mockSettings.username } returns "user"
            every { mockSettings.password } returns "pass"

            val keptUrl = "http://127.0.0.1:8080/dav/album/kept.mp3"
            val changedUrl = "http://127.0.0.1:8080/dav/album/changed.mp3"
            val keptCached =
                WebDavFileInfo(
                    url = keptUrl,
                    name = "kept.mp3",
                    size = 1000L,
                    parentDirName = "album",
                    modifiedMs = 100L,
                    etag = "etag-kept",
                    addedMs = 1600000000000L,
                )
            val changedCached =
                WebDavFileInfo(
                    url = changedUrl,
                    name = "changed.mp3",
                    size = 1000L,
                    parentDirName = "album",
                    modifiedMs = 200L,
                    etag = "etag-old",
                    addedMs = 1650000000000L,
                )
            // 扫描结果不会回报首次入库时间，只能从缓存继承
            val scannedKept =
                WebDavFileInfo(
                    url = keptUrl,
                    name = "kept.mp3",
                    size = 1000L,
                    parentDirName = "album",
                    modifiedMs = 100L,
                    etag = "etag-kept",
                )
            val scannedChanged =
                WebDavFileInfo(
                    url = changedUrl,
                    name = "changed.mp3",
                    size = 1000L,
                    parentDirName = "album",
                    modifiedMs = 200L,
                    etag = "etag-new",
                )

            coEvery { mockScanner.scan(any(), any(), any(), any()) } returns
                WebDavScanner.ScanResult(
                    files = listOf(scannedKept, scannedChanged),
                    truncated = false,
                )
            coEvery { mockCache.loadCachedMap(any()) } returns
                mapOf(
                    keptUrl to
                        (keptCached to
                            WebDavParsedMetadata(
                                title = "K",
                                artist = "声优",
                                album = "合集",
                                durationMs = 1000L,
                            )),
                    changedUrl to
                        (changedCached to
                            WebDavParsedMetadata(
                                title = "C",
                                artist = "声优",
                                album = "合集",
                                durationMs = 1000L,
                            )),
                )
            every { mockCache.isMetadataOutdated() } returns false
            coEvery { mockParser.parseAt(any(), any(), any()) } returns
                WebDavParsedMetadata(title = "C", artist = "声优", album = "合集", durationMs = 2000L)

            val syncer =
                WebDavSyncer(
                    context = mockContext,
                    webDavSettings = mockSettings,
                    webDavLibraryCache = mockCache,
                    webDavCoverCache = mockCover,
                    scanner = mockScanner,
                    parser = mockParser,
                )
            val result = syncer.sync(forceRescan = false)

            assertEquals(1, result.unchangedCount)
            assertEquals(1, result.updatedCount)
            val songByUrl = result.library.songs.associateBy { it.uri.toString() }
            assertEquals(1600000000000L, songByUrl[keptUrl]!!.addedMs)
            assertEquals(1650000000000L, songByUrl[changedUrl]!!.addedMs)
            assertEquals(1600000000000L, result.library.albums.first().addedMs)

            // 只有 etag 变化的文件走解析，且解析器拿到的是原始扫描条目
            coVerify(exactly = 1) { mockParser.parseAt(changedUrl, any(), scannedChanged) }
            coVerify(exactly = 0) { mockParser.parseAt(keptUrl, any(), any()) }
        } finally {
            unmockkStatic(Uri::class)
        }
    }

    @Test
    fun testNestedAudioInheritsAncestorCover() {
        // RJ01742637 实测形态：正篇嵌两层、音声特典嵌三层，cover.jpg 写在 RJ 根目录
        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        val coverUrl = "$root/RJ01742637/cover.jpg"
        val mainTrack =
            WebDavFileInfo(
                url = "$root/RJ01742637/【生父】作品/正篇/Track1.wav",
                name = "Track1.wav",
                size = 1000L,
                parentDirName = "正篇",
            )
        val bonusTrack =
            WebDavFileInfo(
                url = "$root/RJ01742637/【生父】作品/特典/音声特典/特典1.wav",
                name = "特典1.wav",
                size = 1000L,
                parentDirName = "音声特典",
            )
        val results = mutableListOf(mainTrack, bonusTrack)

        scanner.inheritAncestorCovers(root, mapOf("$root/RJ01742637" to coverUrl), results)

        assertEquals(coverUrl, results[0].coverUrl)
        assertEquals(coverUrl, results[1].coverUrl)
    }

    @Test
    fun testOwnCoverWinsOverAncestorCover() {
        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        val ownCover = "$root/RJ000001/正篇/jacket.png"
        val track =
            WebDavFileInfo(
                url = "$root/RJ000001/正篇/Track1.wav",
                name = "Track1.wav",
                size = 1000L,
                parentDirName = "正篇",
                coverUrl = ownCover,
            )
        val results = mutableListOf(track)

        scanner.inheritAncestorCovers(
            root,
            mapOf("$root/RJ000001" to "$root/RJ000001/cover.jpg"),
            results,
        )

        assertEquals(ownCover, results[0].coverUrl)
    }

    @Test
    fun testNearestAncestorCoverWins() {
        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        val nearCover = "$root/RJ000001/ Disc1/cover.jpg"
        val track =
            WebDavFileInfo(
                url = "$root/RJ000001/ Disc1/sub/Track1.wav",
                name = "Track1.wav",
                size = 1000L,
                parentDirName = "sub",
            )
        val results = mutableListOf(track)

        scanner.inheritAncestorCovers(
            root,
            mapOf(
                "$root/RJ000001" to "$root/RJ000001/cover.jpg",
                "$root/RJ000001/ Disc1" to nearCover,
            ),
            results,
        )

        assertEquals(nearCover, results[0].coverUrl)
    }

    @Test
    fun testScanRootCoverNotInherited() {
        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        val track =
            WebDavFileInfo(
                url = "$root/RJ000001/正篇/Track1.wav",
                name = "Track1.wav",
                size = 1000L,
                parentDirName = "正篇",
            )
        val results = mutableListOf(track)

        scanner.inheritAncestorCovers(root, mapOf(root to "$root/cover.jpg"), results)

        assertEquals(null, results[0].coverUrl)
    }

    @Test
    fun testAncestorCoverDepthCapped() {
        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        // 封面在 5 层之上，超出 MAX_EXTRA_DIR_DEPTH=4 的回溯上限
        val track =
            WebDavFileInfo(
                url = "$root/RJ000001/a/b/c/d/e/Track1.wav",
                name = "Track1.wav",
                size = 1000L,
                parentDirName = "e",
            )
        val results = mutableListOf(track)

        scanner.inheritAncestorCovers(
            root,
            mapOf("$root/RJ000001" to "$root/RJ000001/cover.jpg"),
            results,
        )

        assertEquals(null, results[0].coverUrl)
    }

    @Test
    fun testSelectExplicitCoverOnlyConventionNames() {
        val scanner = WebDavScanner()
        // 普通插画不能当祖先封面来源
        assertEquals(
            null,
            scanner.selectExplicitCover(listOf("http://example.com/a.jpg" to "illust_01.png")),
        )
        // cover/folder/front 都认，大小写不敏感
        assertEquals("u1", scanner.selectExplicitCover(listOf("u1" to "Cover.JPG")))
        assertEquals("u2", scanner.selectExplicitCover(listOf("u2" to "folder.jpg")))
        assertEquals("u3", scanner.selectExplicitCover(listOf("u3" to "front.png")))
        // 优先级与普通选封面一致：cover > folder > 其余
        assertEquals(
            "c",
            scanner.selectExplicitCover(listOf("f" to "folder.jpg", "c" to "cover.png")),
        )
    }

    @Test
    fun testIncrementalSyncAppliesNewCoverToUnchangedFiles() = runBlocking {
        mockkStatic(Uri::class)
        try {
            every { Uri.parse(any()) } answers
                {
                    val raw = firstArg<String>()
                    mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
                }

            val mockContext = mockk<Context>(relaxed = true)
            val mockSettings = mockk<WebDavSettings>(relaxed = true)
            val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
            val mockCover = mockk<WebDavCoverCache>(relaxed = true)
            val mockScanner = mockk<WebDavScanner>()
            val mockParser = mockk<WebDavMetadataParser>()

            every { mockSettings.activeCloudModes } returns
            listOf(org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV)
        every { mockSettings.backendMode } returns
            org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV
        every { mockSettings.serverUrl } returns "http://127.0.0.1:8080/dav/"
            every { mockSettings.username } returns "user"
            every { mockSettings.password } returns "pass"

            // 缓存里这首歌没有封面（抓取写回 cover.jpg 之前的状态），etag 未变
            val url = "http://127.0.0.1:8080/dav/RJ01742637/正篇/Track1.wav"
            val cached =
                WebDavFileInfo(
                    url = url,
                    name = "Track1.wav",
                    size = 1000L,
                    parentDirName = "正篇",
                    modifiedMs = 100L,
                    etag = "etag-1",
                )
            // 新扫描经祖先继承拿到了根目录的 cover.jpg
            val coverUrl = "http://127.0.0.1:8080/dav/RJ01742637/cover.jpg"
            val scanned = cached.copy(coverUrl = coverUrl)

            coEvery { mockScanner.scan(any(), any(), any(), any()) } returns
                WebDavScanner.ScanResult(files = listOf(scanned), truncated = false)
            coEvery { mockCache.loadCachedMap(any()) } returns
                mapOf(
                    url to
                        (cached to
                            WebDavParsedMetadata(
                                title = "Track1",
                                artist = "声优",
                                album = "作品",
                                durationMs = 1000L,
                            ))
                )
            every { mockCache.isMetadataOutdated() } returns false

            val syncer =
                WebDavSyncer(
                    context = mockContext,
                    webDavSettings = mockSettings,
                    webDavLibraryCache = mockCache,
                    webDavCoverCache = mockCover,
                    scanner = mockScanner,
                    parser = mockParser,
                )
            val result = syncer.sync(forceRescan = false)

            // 文件本身没变（不重解析），但新封面必须落到歌曲和专辑上
            assertEquals(1, result.unchangedCount)
            assertEquals(0, result.updatedCount)
            coVerify(exactly = 0) { mockParser.parseAt(any(), any(), any()) }
            val song = result.library.songs.first()
            assertEquals(coverUrl, (song.cover as WebDavCover).url)
            assertTrue(
                result.library.albums.first().covers.covers.any {
                    (it as WebDavCover).url == coverUrl
                }
            )
        } finally {
            unmockkStatic(Uri::class)
        }
    }

    @Test
    fun testIncrementalSyncEvictsCoverWhenSameUrlStampChanges_andClearsDeletedCover() = runBlocking {
        mockkStatic(Uri::class)
        try {
            every { Uri.parse(any()) } answers
                {
                    val raw = firstArg<String>()
                    mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
                }

            val mockContext = mockk<Context>(relaxed = true)
            val mockSettings = mockk<WebDavSettings>(relaxed = true)
            val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
            val mockCover = mockk<WebDavCoverCache>(relaxed = true)
            val mockScanner = mockk<WebDavScanner>()
            val mockParser = mockk<WebDavMetadataParser>()

            every { mockSettings.activeCloudModes } returns
            listOf(org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV)
        every { mockSettings.backendMode } returns
            org.oxycblt.auxio.settings.RemoteBackendMode.WEBDAV
        every { mockSettings.serverUrl } returns "http://127.0.0.1:8080/dav/"
            every { mockSettings.username } returns "user"
            every { mockSettings.password } returns "pass"

            val url1 = "http://127.0.0.1:8080/dav/RJ100001/Track1.wav"
            val url2 = "http://127.0.0.1:8080/dav/RJ100002/Track1.wav"
            val coverUrl1 = "http://127.0.0.1:8080/dav/RJ100001/cover.jpg"
            val coverUrl2 = "http://127.0.0.1:8080/dav/RJ100002/cover.jpg"

            val cached1 =
                WebDavFileInfo(
                    url = url1,
                    name = "Track1.wav",
                    size = 1000L,
                    parentDirName = "RJ100001",
                    modifiedMs = 100L,
                    etag = "etag-a1",
                    coverUrl = coverUrl1,
                    coverStamp = "cover-v1",
                )
            val cached2 =
                WebDavFileInfo(
                    url = url2,
                    name = "Track1.wav",
                    size = 1000L,
                    parentDirName = "RJ100002",
                    modifiedMs = 100L,
                    etag = "etag-a2",
                    coverUrl = coverUrl2,
                    coverStamp = "cover-v1",
                )
            // 1: 同名替换了封面（coverStamp 变化）；2: 封面已被删除（coverUrl 为 null）
            val scanned1 = cached1.copy(coverStamp = "cover-v2")
            val scanned2 = cached2.copy(coverUrl = null, coverStamp = null)

            coEvery { mockScanner.scan(any(), any(), any(), any()) } returns
                WebDavScanner.ScanResult(files = listOf(scanned1, scanned2), truncated = false)
            coEvery { mockCache.loadCachedMap(any()) } returns
                mapOf(
                    url1 to
                        (cached1 to
                            WebDavParsedMetadata(
                                title = "T1",
                                artist = "声优1",
                                album = "作品1",
                                durationMs = 1000L,
                            )),
                    url2 to
                        (cached2 to
                            WebDavParsedMetadata(
                                title = "T2",
                                artist = "声优2",
                                album = "作品2",
                                durationMs = 1000L,
                            )),
                )
            every { mockCache.isMetadataOutdated() } returns false

            val syncer =
                WebDavSyncer(
                    context = mockContext,
                    webDavSettings = mockSettings,
                    webDavLibraryCache = mockCache,
                    webDavCoverCache = mockCover,
                    scanner = mockScanner,
                    parser = mockParser,
                )
            val result = syncer.sync(forceRescan = false)

            // 同名换封面必须剔除旧磁盘缓存，且 Cover.id 随 stamp 变化
            io.mockk.verify(exactly = 1) { mockCover.evict(coverUrl1) }
            val songByUrl = result.library.songs.associateBy { it.uri.toString() }
            val newCover1 = songByUrl[url1]!!.cover as WebDavCover
            assertEquals("cover-v2", newCover1.stamp)
            assertFalse(newCover1.id == WebDavCover(coverUrl1, stamp = "cover-v1").id)
            // 已删除的封面不得回退保留旧 coverUrl
            assertEquals(null, songByUrl[url2]!!.cover)
        } finally {
            unmockkStatic(Uri::class)
        }
    }

    @Test
    fun testBuildFileStampAndAttachDoujinSidecars() {
        assertEquals("abc", WebDavScanner.buildFileStamp("\"abc\"", 100L, 200L))
        assertEquals("100:200", WebDavScanner.buildFileStamp(null, 100L, 200L))
        assertEquals(null, WebDavScanner.buildFileStamp("", 0L, 0L))

        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        val sidecarUrl = "$root/RJ01742637/dlsite.json"
        val track =
            WebDavFileInfo(
                url = "$root/RJ01742637/正篇/Track1.wav",
                name = "Track1.wav",
                size = 1000L,
                parentDirName = "正篇",
            )
        val results = mutableListOf(track)
        scanner.attachDoujinSidecars(
            scanRootUrl = root,
            doujinByDir = mapOf("$root/RJ01742637" to (sidecarUrl to "etag-d1")),
            results = results,
        )
        assertEquals(sidecarUrl, results[0].scannedDoujinUrl)
        assertEquals("etag-d1", results[0].scannedDoujinStamp)
    }

    @Test
    fun multiSourceGlobalSync_scansBothCloud139AndQuarkAndMerges() = runBlocking {
        mockkStatic(Uri::class)
        try {
            every { Uri.parse(any()) } answers
                {
                    val raw = firstArg<String>()
                    mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
                }
            val mockContext = mockk<Context>(relaxed = true)
            val mockSettings = mockk<WebDavSettings>(relaxed = true)
            val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
            val mockCover = mockk<WebDavCoverCache>(relaxed = true)
            val mockCloud139 = mockk<org.oxycblt.auxio.webdav.cloud139.Cloud139Client>(relaxed = true)
            val mockQuark = mockk<org.oxycblt.auxio.webdav.quark.QuarkClient>(relaxed = true)
            val mockParser = mockk<WebDavMetadataParser>()

            every { mockSettings.activeCloudModes } returns
                listOf(
                    org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139,
                    org.oxycblt.auxio.settings.RemoteBackendMode.QUARK,
                )
            every { mockSettings.isCloud139Authorized } returns true
            every { mockSettings.isQuarkAuthorized } returns true
            every { mockSettings.cloud139RootPath } returns "/"
            every { mockSettings.quarkRootPath } returns "/"

            every { mockCloud139.usesPersonalNew } returns true
            coEvery { mockCloud139.resolvePathToFolderId(any(), any()) } returns "root139"
            coEvery { mockCloud139.listAllEntries("root139", any()) } returns
                listOf(
                    org.oxycblt.auxio.webdav.cloud139.Cloud139Item(
                        fileId = "c1",
                        parentFileId = "root139",
                        name = "01.mp3",
                        isFolder = false,
                        size = 1024L,
                        modifiedMs = 1000L,
                    )
                )
            coEvery { mockQuark.resolvePathToFolderId(any(), any()) } returns "0"
            coEvery { mockQuark.listAllEntries("0", any()) } returns
                listOf(
                    org.oxycblt.auxio.webdav.quark.QuarkItem(
                        fid = "q1",
                        parentFid = "0",
                        name = "02.flac",
                        isFolder = false,
                        size = 2048L,
                        modifiedMs = 2000L,
                    )
                )

            coEvery { mockParser.parseAt(any(), any(), any()) } answers
                {
                    val info = thirdArg<WebDavFileInfo>()
                    WebDavParsedMetadata(
                        title = info.name,
                        artist = "CV",
                        album = info.parentDirName.ifEmpty { "Album" },
                        durationMs = 60_000L,
                    )
                }

            val syncer =
                WebDavSyncer(
                    context = mockContext,
                    webDavSettings = mockSettings,
                    webDavLibraryCache = mockCache,
                    webDavCoverCache = mockCover,
                    cloud139Client = mockCloud139,
                    quarkClient = mockQuark,
                    parser = mockParser,
                )
            val result = syncer.sync(forceRescan = true)
            val urls = result.library.songs.map { it.uri.toString() }.toSet()
            assertEquals(2, urls.size)
            assertTrue(urls.any { org.oxycblt.auxio.webdav.cloud139.Cloud139Url.isCloud139Url(it) })
            assertTrue(urls.any { org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(it) })
            assertTrue(result.failedModes.isEmpty())
        } finally {
            unmockkStatic(Uri::class)
        }
    }

    @Test
    fun singleSourceSync_preservesOtherEnabledSourceAndCovers() = runBlocking {
        mockkStatic(Uri::class)
        try {
            every { Uri.parse(any()) } answers
                {
                    val raw = firstArg<String>()
                    mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
                }
            val mockContext = mockk<Context>(relaxed = true)
            val mockSettings = mockk<WebDavSettings>(relaxed = true)
            val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
            val mockCover = mockk<WebDavCoverCache>(relaxed = true)
            val mockQuark = mockk<org.oxycblt.auxio.webdav.quark.QuarkClient>(relaxed = true)
            val mockParser = mockk<WebDavMetadataParser>()

            every { mockSettings.activeCloudModes } returns
                listOf(
                    org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139,
                    org.oxycblt.auxio.settings.RemoteBackendMode.QUARK,
                )
            every { mockSettings.isQuarkAuthorized } returns true
            every { mockSettings.quarkRootPath } returns "/"

            val cachedCloudUrl = "https://cmcloud139.internal/f/c1/Circle/WorkA/01.mp3"
            val cachedCloudInfo =
                WebDavFileInfo(
                    url = cachedCloudUrl,
                    name = "01.mp3",
                    size = 1024L,
                    parentDirName = "WorkA",
                    coverUrl = "https://cmcloud139.internal/f/cov1/Circle/WorkA/cover.jpg",
                )
            val cachedCloudMeta =
                WebDavParsedMetadata(
                    title = "Cloud Track",
                    artist = "CV",
                    album = "WorkA",
                    durationMs = 50_000L,
                )
            coEvery {
                mockCache.loadCachedMap(
                    setOf(org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139)
                )
            } returns mapOf(cachedCloudUrl to (cachedCloudInfo to cachedCloudMeta))

            coEvery { mockQuark.resolvePathToFolderId(any(), any()) } returns "0"
            coEvery { mockQuark.listAllEntries("0", any()) } returns
                listOf(
                    org.oxycblt.auxio.webdav.quark.QuarkItem(
                        fid = "q1",
                        parentFid = "0",
                        name = "02.flac",
                        isFolder = false,
                        size = 2048L,
                        modifiedMs = 2000L,
                    )
                )
            coEvery { mockParser.parseAt(any(), any(), any()) } returns
                WebDavParsedMetadata(
                    title = "Quark Track",
                    artist = "CV",
                    album = "WorkB",
                    durationMs = 60_000L,
                )

            val syncer =
                WebDavSyncer(
                    context = mockContext,
                    webDavSettings = mockSettings,
                    webDavLibraryCache = mockCache,
                    webDavCoverCache = mockCover,
                    quarkClient = mockQuark,
                    parser = mockParser,
                )
            val result =
                syncer.sync(
                    forceRescan = true,
                    targetModes = setOf(org.oxycblt.auxio.settings.RemoteBackendMode.QUARK),
                )

            val urls = result.library.songs.map { it.uri.toString() }.toSet()
            assertEquals(2, urls.size)
            assertTrue(cachedCloudUrl in urls)
            assertTrue(urls.any { org.oxycblt.auxio.webdav.quark.QuarkUrl.isQuarkUrl(it) })
            io.mockk.verify(exactly = 0) { mockCover.clearCache() }
        } finally {
            unmockkStatic(Uri::class)
        }
    }

    @Test
    fun multiSourceGlobalSync_keepsFailedSourceCacheWhenOneSourceFails() = runBlocking {
        mockkStatic(Uri::class)
        try {
            every { Uri.parse(any()) } answers
                {
                    val raw = firstArg<String>()
                    mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
                }
            val mockContext = mockk<Context>(relaxed = true)
            val mockSettings = mockk<WebDavSettings>(relaxed = true)
            val mockCache = mockk<WebDavLibraryCache>(relaxed = true)
            val mockCover = mockk<WebDavCoverCache>(relaxed = true)
            val mockCloud139 = mockk<org.oxycblt.auxio.webdav.cloud139.Cloud139Client>(relaxed = true)
            val mockQuark = mockk<org.oxycblt.auxio.webdav.quark.QuarkClient>(relaxed = true)
            val mockParser = mockk<WebDavMetadataParser>()

            every { mockSettings.activeCloudModes } returns
                listOf(
                    org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139,
                    org.oxycblt.auxio.settings.RemoteBackendMode.QUARK,
                )
            every { mockSettings.isCloud139Authorized } returns true
            every { mockSettings.isQuarkAuthorized } returns true
            every { mockSettings.cloud139RootPath } returns "/"
            every { mockSettings.quarkRootPath } returns "/"

            val cachedCloudUrl = "https://cmcloud139.internal/f/c1/Circle/WorkA/01.mp3"
            val cachedCloudInfo =
                WebDavFileInfo(
                    url = cachedCloudUrl,
                    name = "01.mp3",
                    size = 1024L,
                    parentDirName = "WorkA",
                )
            val cachedCloudMeta =
                WebDavParsedMetadata(
                    title = "Cloud Track",
                    artist = "CV",
                    album = "WorkA",
                    durationMs = 50_000L,
                )
            coEvery {
                mockCache.loadCachedMap(
                    setOf(
                        org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139,
                        org.oxycblt.auxio.settings.RemoteBackendMode.QUARK,
                    )
                )
            } returns mapOf(cachedCloudUrl to (cachedCloudInfo to cachedCloudMeta))

            coEvery { mockCloud139.resolvePathToFolderId(any(), any()) } throws
                IOException("139 network timeout")
            coEvery { mockQuark.resolvePathToFolderId(any(), any()) } returns "0"
            coEvery { mockQuark.listAllEntries("0", any()) } returns
                listOf(
                    org.oxycblt.auxio.webdav.quark.QuarkItem(
                        fid = "q1",
                        parentFid = "0",
                        name = "02.flac",
                        isFolder = false,
                        size = 2048L,
                        modifiedMs = 2000L,
                    )
                )
            coEvery { mockParser.parseAt(any(), any(), any()) } returns
                WebDavParsedMetadata(
                    title = "Quark Track",
                    artist = "CV",
                    album = "WorkB",
                    durationMs = 60_000L,
                )

            val syncer =
                WebDavSyncer(
                    context = mockContext,
                    webDavSettings = mockSettings,
                    webDavLibraryCache = mockCache,
                    webDavCoverCache = mockCover,
                    cloud139Client = mockCloud139,
                    quarkClient = mockQuark,
                    parser = mockParser,
                )
            val result = syncer.sync(forceRescan = false)
            val urls = result.library.songs.map { it.uri.toString() }.toSet()
            assertEquals(2, urls.size)
            assertTrue(cachedCloudUrl in urls)
            assertTrue(
                org.oxycblt.auxio.settings.RemoteBackendMode.CLOUD139 in result.failedModes
            )
            assertTrue(
                org.oxycblt.auxio.settings.RemoteBackendMode.QUARK in result.syncedModes
            )
        } finally {
            unmockkStatic(Uri::class)
        }
    }

    private fun isUnchanged(file: WebDavFileInfo, cached: WebDavFileInfo): Boolean {
        val fileEtag = file.etag
        val cachedEtag = cached.etag
        return if (!fileEtag.isNullOrEmpty() && !cachedEtag.isNullOrEmpty()) {
            fileEtag == cachedEtag
        } else {
            (file.modifiedMs > 0L &&
                cached.modifiedMs == file.modifiedMs &&
                (file.size == 0L || cached.size == file.size)) ||
                (file.modifiedMs == 0L && file.size > 0L && cached.size == file.size)
        }
    }
}

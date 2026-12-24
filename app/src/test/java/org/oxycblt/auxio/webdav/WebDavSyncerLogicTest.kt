/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavSyncerLogicTest.kt is part of Auxio.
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
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.cloud139.Cloud139Item
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.quark.QuarkItem
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.auxio.webdav.zip.RemoteZipReader
import org.oxycblt.auxio.webdav.zip.ZipArchiveIndex
import org.oxycblt.auxio.webdav.zip.ZipEntryMeta
import org.oxycblt.auxio.webdav.zip.ZipUrl

/**
 * Pure-JVM logic tests for [WebDavSyncer]: incremental stamp comparison, ZIP archive expansion
 * boundaries (red line #40), and post-sync cover prefetch URL filtering.
 */
class WebDavSyncerLogicTest {

    @Before
    fun setUpUriStatic() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers
            {
                val raw = firstArg<String>()
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
            }
    }

    @After
    fun tearDownUriStatic() {
        unmockkStatic(Uri::class)
    }

    @Test
    fun zeroDurationCacheReparsesOnlyNonZipFiles() = runBlocking {
        val f = fixture()
        val httpUrl = "http://127.0.0.1:8080/dav/a.mp3"
        val zipUrl = ZipUrl.build("http://127.0.0.1:8080/dav/RJ000001/A.zip", "01.mp3")
        val httpFile = info(httpUrl, name = "a.mp3", etag = "etag-a")
        val zipFile = info(zipUrl, name = "01.mp3", etag = "etag-z")
        val zeroMeta =
            WebDavParsedMetadata(title = "T", artist = "CV", album = "Album", durationMs = 0L)

        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(listOf(httpFile, zipFile), truncated = false)
        coEvery { f.libraryCache.loadCachedMap(any()) } returns
            mapOf(httpUrl to (httpFile to zeroMeta), zipUrl to (zipFile to zeroMeta))
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta()

        val result = f.syncer().sync(forceRescan = false)

        assertEquals(1, result.updatedCount)
        assertEquals(1, result.unchangedCount)
        coVerify(exactly = 1) { f.parser.parseAt(httpUrl, any(), httpFile) }
        coVerify(exactly = 0) { f.parser.parseAt(zipUrl, any(), any()) }
    }

    @Test
    fun incrementalSyncFallsBackToModifiedMsAndSizeWhenEtagMissing() = runBlocking {
        val f = fixture()
        val kept = info("http://127.0.0.1:8080/dav/kept.mp3", etag = null, modifiedMs = 1000L, size = 5000L)
        val changed =
            info("http://127.0.0.1:8080/dav/changed.mp3", etag = null, modifiedMs = 2000L, size = 5000L)
        val zeroMtime =
            info("http://127.0.0.1:8080/dav/zero-mtime.mp3", etag = null, modifiedMs = 0L, size = 7000L)
        val cachedKept = kept.copy()
        val cachedChanged = changed.copy(modifiedMs = 1000L)
        val cachedZeroMtime = zeroMtime.copy()

        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(listOf(kept, changed, zeroMtime), truncated = false)
        coEvery { f.libraryCache.loadCachedMap(any()) } returns
            mapOf(
                kept.url to (cachedKept to meta()),
                changed.url to (cachedChanged to meta()),
                zeroMtime.url to (cachedZeroMtime to meta()),
            )
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("Changed")

        val result = f.syncer().sync(forceRescan = false)

        assertEquals(1, result.updatedCount)
        assertEquals(2, result.unchangedCount)
        coVerify(exactly = 1) { f.parser.parseAt(changed.url, any(), changed) }
        coVerify(exactly = 0) { f.parser.parseAt(kept.url, any(), any()) }
        coVerify(exactly = 0) { f.parser.parseAt(zeroMtime.url, any(), any()) }
        assertEquals(3, result.library.songs.size)
    }

    @Test
    fun newAndChangedFilesTriggerParsingWithProgressWhileUnchangedSkipped() = runBlocking {
        val f = fixture()
        val coverUrl = "http://127.0.0.1:8080/dav/RJ000001/cover.jpg"
        val kept = info("http://127.0.0.1:8080/dav/RJ000001/01.mp3", etag = "e-kept")
        val changedCached =
            info(
                "http://127.0.0.1:8080/dav/RJ000001/02.mp3",
                etag = "e-old",
                coverUrl = coverUrl,
                coverStamp = "cover-v1",
            )
        val changedScanned = changedCached.copy(etag = "e-new", coverStamp = "cover-v2")
        val added = info("http://127.0.0.1:8080/dav/RJ000001/03.mp3", etag = "e-added")

        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(listOf(kept, changedScanned, added), truncated = false)
        coEvery { f.libraryCache.loadCachedMap(any()) } returns
            mapOf(kept.url to (kept to meta("K")), changedCached.url to (changedCached to meta("C")))
        coEvery { f.parser.parseAt(any(), any(), any()) } answers
            {
                val file = thirdArg<WebDavFileInfo>()
                meta(title = file.name)
            }

        val progress = mutableListOf<WebDavSyncProgress>()
        val result = f.syncer().sync(forceRescan = false) { progress += it }

        assertEquals(2, result.updatedCount)
        assertEquals(1, result.unchangedCount)
        assertEquals(3, result.library.songs.size)
        coVerify(exactly = 0) { f.parser.parseAt(kept.url, any(), any()) }
        coVerify(exactly = 1) { f.parser.parseAt(changedScanned.url, any(), changedScanned) }
        coVerify(exactly = 1) { f.parser.parseAt(added.url, any(), added) }
        // 变更路径上同名封面 stamp 变动时剔除旧缓存
        verify(exactly = 1) { f.coverCache.evict(coverUrl) }
        assertTrue(WebDavSyncProgress.Comparing(3, 3) in progress)
        assertTrue(WebDavSyncProgress.Parsing(2, 2, 2) in progress)
    }

    @Test
    fun targetedSyncMergesTwoPreservedSourcesAndEvictsOnlyTargetCovers() = runBlocking {
        val f = fixture()
        every { f.settings.activeCloudModes } returns
            listOf(RemoteBackendMode.CLOUD139, RemoteBackendMode.QUARK, RemoteBackendMode.WEBDAV)
        val cloudUrl = Cloud139Url.buildFileUrl("c1", "Circle/WorkA/01.mp3")
        val quarkUrl = QuarkUrl.buildFileUrl("q1", "WorkB/02.flac")
        val oldCover = "http://127.0.0.1:8080/dav/RJ000001/cover-old.jpg"
        val newCover = "http://127.0.0.1:8080/dav/RJ000001/cover-new.jpg"
        val cloudInfo = info(cloudUrl, name = "01.mp3", parentDirName = "WorkA")
        val quarkInfo = info(quarkUrl, name = "02.flac", parentDirName = "WorkB")
        val webdavInfo =
            info(
                "http://127.0.0.1:8080/dav/RJ000001/03.mp3",
                name = "03.mp3",
                etag = "e-new",
                coverUrl = newCover,
            )
        coEvery { f.libraryCache.loadCachedMap(setOf(RemoteBackendMode.CLOUD139, RemoteBackendMode.QUARK)) } returns
            mapOf(cloudUrl to (cloudInfo to meta("Cloud")), quarkUrl to (quarkInfo to meta("Quark")))
        coEvery { f.libraryCache.loadCachedMap(setOf(RemoteBackendMode.WEBDAV)) } returns
            mapOf(
                webdavInfo.url to
                    (webdavInfo.copy(etag = "e-old", coverUrl = oldCover) to meta("Old"))
            )
        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(listOf(webdavInfo), truncated = false)
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("WebDAV")

        val result =
            f.syncer().sync(
                forceRescan = true,
                targetModes = setOf(RemoteBackendMode.WEBDAV),
            )

        val urls = result.library.songs.map { it.uri.toString() }.toSet()
        assertEquals(3, urls.size)
        assertTrue(cloudUrl in urls)
        assertTrue(quarkUrl in urls)
        assertTrue(webdavInfo.url in urls)
        verify(exactly = 1) { f.coverCache.evict(oldCover) }
        verify(exactly = 0) { f.coverCache.clearCache() }
        coVerify(exactly = 1) { f.parser.parseAt(webdavInfo.url, any(), webdavInfo) }
    }

    @Test
    fun zipExpansionRecursesIntoPlainStoreNestedZipAndSelectsInnerCover() = runBlocking {
        val f = fixture()
        val archiveUrl = "http://127.0.0.1:8080/dav/RJ000001/outer.zip"
        val innerZipUrl = ZipUrl.build(archiveUrl, "MP3.zip")
        val expectedCover = ZipUrl.build(archiveUrl, "cover.jpg")
        val expectedTrack = ZipUrl.build(innerZipUrl, "01.mp3")

        coEvery { f.zipReader.loadIndex(archiveUrl) } returns
            index(
                archiveUrl,
                zipEntry("cover.jpg", crc32 = 22),
                zipEntry("MP3.zip", crc32 = 11),
                zipEntry("notes.txt", crc32 = 33),
            )
        coEvery { f.zipReader.loadIndex(innerZipUrl) } returns
            index(
                innerZipUrl,
                zipEntry("01.mp3", crc32 = 44, uncompressedSize = 2048L),
                zipEntry("inner.jpg", crc32 = 55),
            )
        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(
                listOf(info(archiveUrl, name = "outer.zip", parentDirName = "RJ000001", etag = "z-outer")),
                truncated = false,
            )
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("Nested")

        val result = f.syncer().sync(forceRescan = false)

        assertEquals(1, result.library.songs.size)
        val song = result.library.songs.first() as WebDavSong
        assertEquals(expectedTrack, song.uri.toString())
        assertEquals("z3:z-outer#44", song.etag)
        assertEquals(expectedCover, (song.cover as WebDavCover).url)
        assertEquals(3, (song.album as WebDavAlbum).extraMedia.size)
        coVerify(exactly = 1) { f.zipReader.loadIndex(archiveUrl) }
        coVerify(exactly = 1) { f.zipReader.loadIndex(innerZipUrl) }
        coVerify(exactly = 2) { f.zipReader.loadIndex(any()) }
    }

    @Test
    fun zipExpansionKeepsDeflateAndEncryptedInnerZipsAsPlaceholders() = runBlocking {
        val f = fixture()
        val archiveUrl = "http://127.0.0.1:8080/dav/outer.zip"
        coEvery { f.zipReader.loadIndex(archiveUrl) } returns
            index(
                archiveUrl,
                zipEntry("01.mp3", crc32 = 101),
                zipEntry(
                    "deflate.zip",
                    crc32 = 102,
                    compressionMethod = ZipEntryMeta.METHOD_DEFLATE,
                ),
                zipEntry("zipcrypto.zip", crc32 = 103, encrypted = true),
                zipEntry(
                    "aes.zip",
                    crc32 = 104,
                    compressionMethod = ZipEntryMeta.METHOD_WINZIP_AES,
                    actualCompressionMethod = ZipEntryMeta.METHOD_STORE,
                    encrypted = true,
                ),
            )
        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(
                listOf(info(archiveUrl, name = "outer.zip", etag = "z-outer")),
                truncated = false,
            )
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("Placeholder")

        val result = f.syncer().sync(forceRescan = false)

        val byUrl = result.library.songs.filterIsInstance<WebDavSong>().associateBy { it.uri.toString() }
        assertEquals(4, byUrl.size)
        assertEquals("z3:z-outer#101", byUrl[ZipUrl.build(archiveUrl, "01.mp3")]?.etag)
        assertEquals("z3:z-outer#102", byUrl[ZipUrl.build(archiveUrl, "deflate.zip")]?.etag)
        assertEquals("z3:z-outer#103", byUrl[ZipUrl.build(archiveUrl, "zipcrypto.zip")]?.etag)
        assertEquals("z3:z-outer#104", byUrl[ZipUrl.build(archiveUrl, "aes.zip")]?.etag)
        // 红线 #40：非 STORE / 加密内层 ZIP 只保留占位条目，扫描期绝不解析其中心目录
        coVerify(exactly = 1) { f.zipReader.loadIndex(archiveUrl) }
        coVerify(exactly = 1) { f.zipReader.loadIndex(any()) }
    }

    @Test
    fun zipExpansionStopsNestedRecursionAtDepthThree() = runBlocking {
        val f = fixture()
        val aUrl = "http://127.0.0.1:8080/dav/A.zip"
        val aInner = ZipUrl.build(aUrl, "a.zip")
        val bInner = ZipUrl.build(aInner, "b.zip")
        val cInner = ZipUrl.build(bInner, "c.zip")
        val dInner = ZipUrl.build(cInner, "d.zip")

        coEvery { f.zipReader.loadIndex(aUrl) } returns index(aUrl, zipEntry("a.zip", crc32 = 1))
        coEvery { f.zipReader.loadIndex(aInner) } returns index(aInner, zipEntry("b.zip", crc32 = 2))
        coEvery { f.zipReader.loadIndex(bInner) } returns index(bInner, zipEntry("c.zip", crc32 = 3))
        coEvery { f.zipReader.loadIndex(cInner) } returns
            index(cInner, zipEntry("deep.mp3", crc32 = 4), zipEntry("d.zip", crc32 = 5))
        coEvery { f.zipReader.loadIndex(dInner) } returns
            index(dInner, zipEntry("never.mp3", crc32 = 6))
        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(
                listOf(info(aUrl, name = "A.zip", etag = "z-a")),
                truncated = false,
            )
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("Deep")

        val result = f.syncer().sync(forceRescan = false)

        val urls = result.library.songs.map { it.uri.toString() }.toSet()
        assertEquals(2, urls.size)
        assertTrue(ZipUrl.build(cInner, "deep.mp3") in urls)
        assertTrue(ZipUrl.build(cInner, "d.zip") in urls)
        assertTrue(ZipUrl.build(dInner, "never.mp3") !in urls)
        coVerify(exactly = 4) { f.zipReader.loadIndex(any()) }
        coVerify(exactly = 0) { f.zipReader.loadIndex(dInner) }
    }

    @Test
    fun zipExpansionReusesCachedArchiveEntriesWhenStampMatchesAndReloadsOnStampChange() =
        runBlocking {
            val f = fixture()
            val archiveUrl = "http://127.0.0.1:8080/dav/RJ000001/A.zip"
            val virtualUrl = ZipUrl.build(archiveUrl, "01.mp3")
            val cachedCover = "http://127.0.0.1:8080/dav/RJ000001/cached-cover.jpg"
            val cachedEntry =
                info(
                    virtualUrl,
                    name = "01.mp3",
                    size = 1024L,
                    parentDirName = "A",
                    etag = "z3:stamp-1#777",
                    coverUrl = cachedCover,
                )
            coEvery { f.libraryCache.loadCachedMap(any()) } returns
                mapOf(virtualUrl to (cachedEntry to meta("Cached", durationMs = 90_000L)))
            coEvery { f.zipReader.loadIndex(archiveUrl) } returns
                index(archiveUrl, zipEntry("01.mp3", crc32 = 888))
            coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("Reloaded")
            var archiveEtag = "stamp-1"
            coEvery { f.scanner.scan(any(), any(), any(), any()) } answers
                {
                    WebDavScanner.ScanResult(
                        listOf(
                            info(archiveUrl, name = "A.zip", parentDirName = "RJ000001", etag = archiveEtag)
                        ),
                        truncated = false,
                    )
                }

            val first = f.syncer().sync(forceRescan = false)
            assertEquals(0, first.updatedCount)
            assertEquals(1, first.unchangedCount)
            assertEquals("z3:stamp-1#777", (first.library.songs.first() as WebDavSong).etag)
            assertEquals(cachedCover, (first.library.songs.first().cover as WebDavCover).url)
            coVerify(exactly = 0) { f.zipReader.loadIndex(any()) }

            archiveEtag = "stamp-2"
            val second = f.syncer().sync(forceRescan = false)
            assertEquals(1, second.updatedCount)
            assertEquals(0, second.unchangedCount)
            assertEquals("z3:stamp-2#888", (second.library.songs.first() as WebDavSong).etag)
            coVerify(exactly = 1) { f.zipReader.loadIndex(archiveUrl) }
            coVerify(exactly = 1) { f.parser.parseAt(virtualUrl, any(), any()) }
        }

    @Test
    fun zipExpansionSkipsDirectoriesAppleDoubleAndSurvivesIndexFailure() = runBlocking {
        val f = fixture()
        val archiveUrl = "http://127.0.0.1:8080/dav/empty.zip"
        val scannedZip = info(archiveUrl, name = "empty.zip", etag = "z-empty")
        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(listOf(scannedZip), truncated = false)
        var indexCalls = 0
        coEvery { f.zipReader.loadIndex(archiveUrl) } answers
            {
                if (indexCalls++ == 0) {
                    index(
                        archiveUrl,
                        zipEntry("Album/", isDirectory = true),
                        zipEntry("._01.mp3"),
                        zipEntry("cover.jpg"),
                        zipEntry("notes.txt"),
                        zipEntry("book.pdf"),
                    )
                } else {
                    throw IOException("central directory unavailable")
                }
            }

        // 1. 仅有目录 / AppleDouble / 图片 / 文档，无音轨 -> 安全返回空曲库
        val noAudio = f.syncer().sync(forceRescan = false)
        assertTrue(noAudio.library.songs.isEmpty())
        assertEquals(0, noAudio.updatedCount)
        assertTrue(noAudio.failedModes.isEmpty())

        // 2. 中心目录读取抛异常 -> runCatching 吞掉并安全返回
        val broken = f.syncer().sync(forceRescan = false)
        assertTrue(broken.library.songs.isEmpty())
        assertEquals(0, broken.updatedCount)
        assertTrue(broken.failedModes.isEmpty())

        coVerify(exactly = 2) { f.zipReader.loadIndex(archiveUrl) }
        coVerify(exactly = 0) { f.parser.parseAt(any(), any(), any()) }
    }

    @Test
    fun postSyncCoverPrefetchFiltersCloud139CoversAndUnwrapsZipRootArchive() = runBlocking {
        val f = fixture()
        every { f.settings.activeCloudModes } returns listOf(RemoteBackendMode.CLOUD139)
        every { f.cloud139Client.usesPersonalNew } returns true
        coEvery { f.cloud139Client.resolvePathToFolderId(any(), any()) } returns "root139"
        coEvery { f.cloud139Client.listAllEntries("root139", any()) } returns
            listOf(
                Cloud139Item("c-zip", "root139", "A.zip", false, 1000L, 1000L),
                Cloud139Item("c-album", "root139", "Album", true, 0L, 1000L),
            )
        coEvery { f.cloud139Client.listAllEntries("c-album", any()) } returns
            listOf(
                Cloud139Item("c-mp3", "c-album", "02.mp3", false, 1000L, 1000L),
                Cloud139Item("c-cover", "c-album", "cover.jpg", false, 100L, 1000L),
            )
        val rootZipUrl = Cloud139Url.buildFileUrl("c-zip", "A.zip")
        val zipCoverUrl = ZipUrl.build(rootZipUrl, "cover.jpg")
        val directCoverUrl = Cloud139Url.buildFileUrl("c-cover", "Album/cover.jpg")
        coEvery { f.zipReader.loadIndex(rootZipUrl) } returns
            index(rootZipUrl, zipEntry("01.mp3", crc32 = 1), zipEntry("cover.jpg", crc32 = 2))
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("139")
        every { f.coverCache.hasCachedCover(any()) } answers
            {
                firstArg<String>() == directCoverUrl
            }

        f.syncer().sync(forceRescan = false)

        val prefetched = slot<Collection<String>>()
        coVerify(exactly = 1) { f.cloud139Client.prefetchVirtualUrls(capture(prefetched)) }
        assertEquals(listOf(rootZipUrl), prefetched.captured.toList())
        verify { f.coverCache.hasCachedCover(zipCoverUrl) }
    }

    @Test
    fun postSyncCoverPrefetchQuarkFiltersAlreadyCachedCovers() = runBlocking {
        val f = fixture()
        every { f.settings.activeCloudModes } returns listOf(RemoteBackendMode.QUARK)
        coEvery { f.quarkClient.resolvePathToFolderId(any(), any()) } returns "0"
        coEvery { f.quarkClient.listAllEntries("0", any()) } returns
            listOf(
                QuarkItem("q1", "0", "01.mp3", false, 1000L, 1000L),
                QuarkItem("qc", "0", "cover.jpg", false, 100L, 1000L),
            )
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("Quark")
        val songUrl = QuarkUrl.buildFileUrl("q1", "01.mp3")
        val coverUrl = QuarkUrl.buildFileUrl("qc", "cover.jpg")

        // 封面已缓存：只有解析阶段的音轨直链预热，不重复预热封面
        every { f.coverCache.hasCachedCover(any()) } returns true
        f.syncer().sync(forceRescan = false)
        coVerify(exactly = 1) { f.quarkClient.prefetchVirtualUrls(listOf(songUrl)) }
        coVerify(exactly = 0) { f.quarkClient.prefetchVirtualUrls(listOf(coverUrl)) }

        // 封面未缓存：额外预热该夸克封面
        every { f.coverCache.hasCachedCover(any()) } returns false
        f.syncer().sync(forceRescan = false)
        coVerify(exactly = 1) { f.quarkClient.prefetchVirtualUrls(listOf(coverUrl)) }
        coVerify(exactly = 2) { f.quarkClient.prefetchVirtualUrls(listOf(songUrl)) }
        coVerify(exactly = 0) { f.cloud139Client.prefetchVirtualUrls(any(), any()) }
    }

    @Test
    fun postSyncCoverPrefetchIgnoresZipCoversFromOtherHosts() = runBlocking {
        val f = fixture()
        every { f.settings.activeCloudModes } returns
            listOf(RemoteBackendMode.CLOUD139, RemoteBackendMode.WEBDAV)
        every { f.cloud139Client.usesPersonalNew } returns true
        coEvery { f.cloud139Client.resolvePathToFolderId(any(), any()) } returns "root139"
        coEvery { f.cloud139Client.listAllEntries("root139", any()) } returns
            listOf(
                Cloud139Item("c1", "root139", "01.mp3", false, 1000L, 1000L),
                Cloud139Item("cc", "root139", "cover.jpg", false, 100L, 1000L),
            )
        val cloudCoverUrl = Cloud139Url.buildFileUrl("cc", "cover.jpg")
        val webdavZipUrl = "http://127.0.0.1:8080/dav/RJ000001/B.zip"
        val webdavZipCoverUrl = ZipUrl.build(webdavZipUrl, "cover.jpg")
        coEvery { f.zipReader.loadIndex(webdavZipUrl) } returns
            index(webdavZipUrl, zipEntry("01.mp3", crc32 = 1), zipEntry("cover.jpg", crc32 = 2))
        coEvery { f.scanner.scan(any(), any(), any(), any()) } returns
            WebDavScanner.ScanResult(
                listOf(info(webdavZipUrl, name = "B.zip", parentDirName = "RJ000001", etag = "z-b")),
                truncated = false,
            )
        coEvery { f.parser.parseAt(any(), any(), any()) } returns meta("Mixed")
        every { f.coverCache.hasCachedCover(any()) } returns false

        f.syncer().sync(forceRescan = false)

        val prefetched = slot<Collection<String>>()
        coVerify(exactly = 1) { f.cloud139Client.prefetchVirtualUrls(capture(prefetched)) }
        assertEquals(listOf(cloudCoverUrl), prefetched.captured.toList())
        verify { f.coverCache.hasCachedCover(webdavZipCoverUrl) }
    }

    @Test
    fun emptyCloud139ScanWithNoCacheReturnsEmptyResultWithoutPrefetch() = runBlocking {
        val f = fixture()
        every { f.settings.activeCloudModes } returns listOf(RemoteBackendMode.CLOUD139)
        coEvery { f.cloud139Client.resolvePathToFolderId(any(), any()) } returns "root139"
        coEvery { f.cloud139Client.listAllEntries("root139", any()) } returns emptyList()
        coEvery { f.libraryCache.loadCachedMap(any()) } returns emptyMap()
        every { f.libraryCache.hasCachedLibrary(any()) } returns false

        val result = f.syncer().sync(forceRescan = false)

        assertTrue(result.library.songs.isEmpty())
        assertEquals(0, result.updatedCount)
        assertEquals(0, result.unchangedCount)
        assertTrue(result.failedModes.isEmpty())
        assertEquals(setOf(RemoteBackendMode.CLOUD139), result.syncedModes)
        coVerify(exactly = 0) { f.parser.parseAt(any(), any(), any()) }
        coVerify(exactly = 0) { f.cloud139Client.prefetchVirtualUrls(any(), any()) }
        verify(exactly = 0) { f.coverCache.hasCachedCover(any()) }
        verify(exactly = 0) { f.coverCache.clearCache() }
        verify(exactly = 0) { f.coverCache.evict(any()) }
    }

    private fun fixture() =
        Fixture().apply {
            coEvery { scanner.scan(any(), any(), any(), any()) } returns
                WebDavScanner.ScanResult(emptyList(), truncated = false)
            coEvery { libraryCache.loadCachedMap(any()) } returns emptyMap()
            every { libraryCache.isMetadataOutdated() } returns false
            every { libraryCache.hasCachedLibrary(any()) } returns false
        }

    private class Fixture {
        val context: Context = mockk(relaxed = true)
        val settings: WebDavSettings = mockk(relaxed = true)
        val libraryCache: WebDavLibraryCache = mockk(relaxed = true)
        val coverCache: WebDavCoverCache = mockk(relaxed = true)
        val cloud139Client: Cloud139Client = mockk(relaxed = true)
        val quarkClient: QuarkClient = mockk(relaxed = true)
        val smbClient: SmbClient = mockk(relaxed = true)
        val zipReader: RemoteZipReader = mockk(relaxed = true)
        val scanner: WebDavScanner = mockk(relaxed = true)
        val parser: WebDavMetadataParser = mockk(relaxed = true)

        init {
            every { settings.activeCloudModes } returns listOf(RemoteBackendMode.WEBDAV)
            every { settings.backendMode } returns RemoteBackendMode.WEBDAV
            every { settings.serverUrl } returns "http://127.0.0.1:8080/dav/"
            every { settings.username } returns "user"
            every { settings.password } returns "pass"
            every { settings.cloud139RootPath } returns "/"
            every { settings.quarkRootPath } returns "/"
            every { settings.isCloud139Authorized } returns true
            every { settings.isQuarkAuthorized } returns true
            every { cloud139Client.usesPersonalNew } returns true
        }

        fun syncer(): WebDavSyncer =
            WebDavSyncer(
                context = context,
                webDavSettings = settings,
                webDavLibraryCache = libraryCache,
                webDavCoverCache = coverCache,
                cloud139Client = cloud139Client,
                smbClient = smbClient,
                quarkClient = quarkClient,
                remoteZipReader = zipReader,
                scanner = scanner,
                parser = parser,
            )
    }

    private fun info(
        url: String,
        name: String = url.substringAfterLast('/'),
        size: Long = 1000L,
        parentDirName: String = "Album",
        modifiedMs: Long = 100L,
        etag: String? = "etag-$name",
        coverUrl: String? = null,
        coverStamp: String? = null,
    ): WebDavFileInfo =
        WebDavFileInfo(
            url = url,
            name = name,
            size = size,
            parentDirName = parentDirName,
            modifiedMs = modifiedMs,
            etag = etag,
            coverUrl = coverUrl,
            coverStamp = coverStamp,
        )

    private fun meta(
        title: String = "Title",
        durationMs: Long = 60_000L,
    ): WebDavParsedMetadata =
        WebDavParsedMetadata(
            title = title,
            artist = "CV",
            album = "Album",
            durationMs = durationMs,
        )

    private fun zipEntry(
        path: String,
        crc32: Long = 100L,
        uncompressedSize: Long = 1024L,
        compressionMethod: Int = ZipEntryMeta.METHOD_STORE,
        actualCompressionMethod: Int = compressionMethod,
        encrypted: Boolean = false,
        isDirectory: Boolean = false,
    ): ZipEntryMeta =
        ZipEntryMeta(
            path = path,
            isDirectory = isDirectory,
            compressionMethod = compressionMethod,
            actualCompressionMethod = actualCompressionMethod,
            encrypted = encrypted,
            aesStrength = if (compressionMethod == ZipEntryMeta.METHOD_WINZIP_AES) 2 else 0,
            generalFlags = if (encrypted) 1 else 0,
            crc32 = crc32,
            modTime = 0,
            compressedSize = uncompressedSize,
            uncompressedSize = uncompressedSize,
            localHeaderOffset = 0L,
        )

    private fun index(
        archiveUrl: String,
        vararg entries: ZipEntryMeta,
    ): ZipArchiveIndex =
        ZipArchiveIndex(
            archiveUrl = archiveUrl,
            archiveSize = 100_000L,
            entries = entries.toList(),
            hasEncryptedEntries = entries.any { it.encrypted },
        )
}

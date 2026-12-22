/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryFastCacheTest.kt is part of Auxio.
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

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.webdav.doujin.DoujinCharacter
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.DoujinSection
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.auxio.webdav.doujin.DoujinSeriesWork

class WebDavLibraryFastCacheTest {
    private val tempDirs = mutableListOf<File>()

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val raw = firstArg<String>()
            mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun newTempFile(): File {
        val dir = java.nio.file.Files.createTempDirectory("fast_cache_test").toFile()
        tempDirs.add(dir)
        return File(dir, WebDavLibraryFastCache.FAST_FILE_NAME)
    }

    @Test
    fun roundTrip_filtersModesAndPreservesSpansAndInvalidatesOnMismatch() {
        val fastFile = newTempFile()
        val albumKey = "CircleA|||WorkA"
        val extra =
            ExtraMediaItem(
                name = "script.pdf",
                uri = Uri.parse("https://cmcloud139.internal/f/id1/WorkA/script.pdf"),
                type = ExtraMediaItem.MediaType.PDF,
                sizeBytes = 2048L,
                parentDirName = "bonus",
            )
        val dm =
            DoujinMeta(
                productId = "RJ01234567",
                rjAliases = listOf("RJ01234567", "RJ00000001"),
                title = "测试作品",
                sellerCircle = "Seller",
                origCircle = "CircleA",
                origCircleNormkey = "circlea",
                origCircleId = "RG123",
                cv = listOf("CV1", "CV2"),
                releaseDate = "2026-01-01",
                purchaseDate = "2026-01-02",
                officialPriceJpy = 1100,
                paidJpy = 880,
                sections = listOf(DoujinSection(DoujinSectionKind.STORY, "简介", "正文内容")),
                castNames = listOf("角色A"),
                seriesName = "测试系列",
                workType = "SOU",
                onSale = true,
                circleWorkCount = 12,
                seriesWorks =
                    listOf(
                        DoujinSeriesWork(
                            productId = "RJ01234568",
                            title = "续篇",
                            releaseDate = "2026-02-01",
                            coverUrl = "https://img.dlsite.jp/a.jpg",
                            editionIds = listOf("RJ01234568", "RJ01234569"),
                        )
                    ),
                seriesSource = "self",
                characters = listOf(DoujinCharacter("角色A", "介绍", listOf("别名A"))),
                readBlocks = listOf(DoujinSection(DoujinSectionKind.CAST, "人物", "角色说明")),
                seriesWorksVintage = 2,
                genres = listOf("ASMR"),
                customGenres = listOf("中文"),
                coverUrl = "https://img.dlsite.jp/main.jpg",
                seriesId = "SRI001",
                seriesOverride = "",
                origProductId = "RJ01234567",
                origReleaseDate = "2026-01-01",
                editionIds = listOf("RJ01234567"),
            )

        val cloudSong =
            Triple(
                WebDavFileInfo(
                    url = "https://cmcloud139.internal/f/abc123/WorkA/01.flac",
                    name = "01.flac",
                    size = 10_000_000L,
                    parentDirName = "WorkA",
                    modifiedMs = 1700000000000L,
                    coverUrl = "https://cmcloud139.internal/f/cov1/WorkA/cover.jpg",
                    coverStamp = "st1",
                    etag = "e1",
                    path = "f/abc123/WorkA/01.flac",
                    addedMs = 1700000001000L,
                ),
                WebDavParsedMetadata(
                    title = "Track 1",
                    artist = "CV1",
                    artists = listOf("CV1"),
                    album = "WorkA",
                    track = 1,
                    durationMs = 300_000L,
                    albumArtist = "CircleA",
                    genre = "ASMR",
                    year = "2026",
                    trackNo = 1,
                    trackTotal = 5,
                    discNo = 1,
                    discTotal = 1,
                    bitrateKbps = 900,
                    sampleRateHz = 48000,
                    format = "FLAC",
                    rjCode = "RJ01234567",
                ),
                albumKey,
            )
        val webdavSong =
            Triple(
                WebDavFileInfo(
                    url = "http://nas.local/dav/WorkB/01.mp3",
                    name = "01.mp3",
                    size = 5_000_000L,
                    parentDirName = "WorkB",
                    modifiedMs = 1700000000000L,
                    path = "dav/WorkB/01.mp3",
                    addedMs = 1700000002000L,
                ),
                WebDavParsedMetadata(
                    title = "WebDAV Track",
                    artist = "CV3",
                    artists = listOf("CV3"),
                    album = "WorkB",
                    track = 1,
                    durationMs = 120_000L,
                ),
                "CircleB|||WorkB",
            )

        val spans =
            mapOf(
                cloudSong.first.url to LyricsSpan(1024L, 512),
                webdavSong.first.url to LyricsSpan(4096L, 256),
            )
        val snapshot =
            WebDavLibraryFastCache.SnapshotData(
                albumExtras = mapOf(albumKey to listOf(extra)),
                albumDoujin = mapOf(albumKey to dm),
                albumDoujinStamps = mapOf(albumKey to "ds1"),
                songs = listOf(cloudSong, webdavSong),
                lyricsSpans = spans,
                outdatedDoujinProductIds = setOf("RJ999999"),
            )

        WebDavLibraryFastCache.write(fastFile, sourceLength = 123456L, sourceLastModified = 987654L, data = snapshot)

        // 1. 仅加载 CLOUD139 模式：跳过 WEBDAV 歌曲，但完整保留所有歌词 span 与专辑元数据
        val cloudOnly =
            WebDavLibraryFastCache.readIfFresh(
                fastFile = fastFile,
                sourceLength = 123456L,
                sourceLastModified = 987654L,
                allowedModes = setOf(RemoteBackendMode.CLOUD139),
            )
        assertNotNull(cloudOnly)
        assertEquals(1, cloudOnly!!.entries.size)
        val (loadedFile, loadedMeta) = cloudOnly.entries.single()
        assertEquals(cloudSong.first.url, loadedFile.url)
        assertEquals("f/abc123/WorkA/01.flac", loadedFile.path)
        assertEquals(1, loadedFile.extraMedia.size)
        assertEquals("script.pdf", loadedFile.extraMedia.single().name)
        assertEquals(dm, loadedFile.doujinMeta)
        assertEquals("ds1", loadedFile.doujinStamp)
        assertEquals(cloudSong.second, loadedMeta)
        assertEquals(2, cloudOnly.lyricsSpans.size)
        assertEquals(4096L, cloudOnly.lyricsSpans[webdavSong.first.url]?.offset)
        assertEquals(setOf("RJ999999"), cloudOnly.outdatedDoujinProductIds)

        // 2. 源文件长度或修改时间变化时自动失效返回 null
        assertNull(
            WebDavLibraryFastCache.readIfFresh(
                fastFile = fastFile,
                sourceLength = 123457L,
                sourceLastModified = 987654L,
                allowedModes = null,
            )
        )
    }

    @Test
    fun v2Pool_deduplicatesSharedExtrasAndPrefixCompressesSpans() {
        val fastFile = newTempFile()
        val sharedExtra =
            ExtraMediaItem(
                name = "cover.jpg",
                uri = Uri.parse("https://cmcloud139.internal/f/shared/very_long_directory_name/cover.jpg"),
                type = ExtraMediaItem.MediaType.IMAGE,
                sizeBytes = 65536L,
                parentDirName = "shared_dir",
            )
        val song1 =
            Triple(
                WebDavFileInfo(
                    url = "https://cmcloud139.internal/f/id1/SameDir/01_track.mp3",
                    name = "01_track.mp3",
                    size = 1000L,
                    parentDirName = "SameDir",
                    modifiedMs = 1L,
                    path = "f/id1/SameDir/01_track.mp3",
                ),
                WebDavParsedMetadata(title = "T1", artist = "CV1", album = "A1"),
                "C1|||A1",
            )
        val song2 =
            Triple(
                WebDavFileInfo(
                    url = "https://cmcloud139.internal/f/id1/SameDir/02_track.mp3",
                    name = "02_track.mp3",
                    size = 2000L,
                    parentDirName = "SameDir",
                    modifiedMs = 2L,
                    path = "f/id1/SameDir/02_track.mp3",
                ),
                WebDavParsedMetadata(title = "T2", artist = "CV1", album = "A2"),
                "C1|||A2",
            )
        val snapshot =
            WebDavLibraryFastCache.SnapshotData(
                albumExtras = mapOf("C1|||A1" to listOf(sharedExtra), "C1|||A2" to listOf(sharedExtra)),
                albumDoujin = emptyMap(),
                albumDoujinStamps = emptyMap(),
                songs = listOf(song1, song2),
                lyricsSpans =
                    mapOf(
                        song1.first.url to LyricsSpan(100L, 50),
                        song2.first.url to LyricsSpan(200L, 80),
                    ),
                outdatedDoujinProductIds = emptySet(),
            )
        WebDavLibraryFastCache.write(fastFile, 500L, 600L, snapshot)
        val loaded = WebDavLibraryFastCache.readIfFresh(fastFile, 500L, 600L, null)!!
        assertEquals(2, loaded.entries.size)
        // 两张专辑共享同一个池化 ExtraMediaItem 实例，避免重复分配
        org.junit.Assert.assertSame(
            loaded.entries[0].first.extraMedia.single(),
            loaded.entries[1].first.extraMedia.single(),
        )
        assertEquals(100L, loaded.lyricsSpans[song1.first.url]?.offset)
        assertEquals(50, loaded.lyricsSpans[song1.first.url]?.byteCount)
        assertEquals(200L, loaded.lyricsSpans[song2.first.url]?.offset)
        assertEquals(80, loaded.lyricsSpans[song2.first.url]?.byteCount)
    }

    @Test
    fun v3PrecomputedUidAndAnchor_roundTripsCorrectly() {
        val fastFile = newTempFile()
        val url = "https://cmcloud139.internal/f/abc123/WorkA/01.flac"
        val fileInfo =
            WebDavFileInfo(
                url = url,
                name = "01.flac",
                size = 1000L,
                parentDirName = "WorkA",
                modifiedMs = 1L,
                path = "f/abc123/WorkA/01.flac",
                addedMs = 2L,
            )
        // 带特典，确保读取时走 fileInfo.copy(...) 分支：预计算字段必须在 copy 之后回填
        val extra =
            ExtraMediaItem(
                name = "bonus.txt",
                uri = Uri.parse("https://cmcloud139.internal/f/abc123/WorkA/bonus.txt"),
                type = ExtraMediaItem.MediaType.TXT,
                sizeBytes = 128L,
                parentDirName = "WorkA",
            )
        val albumKey = "CircleA|||WorkA"
        val snapshot =
            WebDavLibraryFastCache.SnapshotData(
                albumExtras = mapOf(albumKey to listOf(extra)),
                albumDoujin = emptyMap(),
                albumDoujinStamps = emptyMap(),
                songs =
                    listOf(
                        Triple(
                            fileInfo,
                            WebDavParsedMetadata(title = "T", artist = "CV1", album = "WorkA"),
                            albumKey,
                        )
                    ),
                lyricsSpans = emptyMap(),
                outdatedDoujinProductIds = emptySet(),
            )

        WebDavLibraryFastCache.write(fastFile, 100L, 200L, snapshot)
        val loaded = WebDavLibraryFastCache.readIfFresh(fastFile, 100L, 200L, null)
        assertNotNull(loaded)
        val loadedFile = loaded!!.entries.single().first
        assertEquals(1, loadedFile.extraMedia.size)

        // v3：预计算 UID 与 createMusicUid('s', url) 逐比特一致
        assertEquals(createMusicUid('s', url), loadedFile.precomputedUid)
        // 锚点非空，且与直接从 WebDavFileInfo 计算的结果一致
        val (expectedAnchor, expectedSigned) = WebDavLibraryBuilder.anchorPath(fileInfo)
        org.junit.Assert.assertFalse(loadedFile.precomputedAnchorKey.isNullOrEmpty())
        assertEquals(expectedAnchor, loadedFile.precomputedAnchorKey)
        assertEquals(expectedSigned, loadedFile.precomputedIsSigned)

        // 低磁盘空间保护：极高阈值下应判定空间不足（usable==0 的虚拟 FS 按未知处理除外）
        if ((fastFile.parentFile?.usableSpace ?: 1L) > 0) {
            org.junit.Assert.assertFalse(
                WebDavLibraryFastCache.hasEnoughDiskSpaceForFast(fastFile.parentFile, Long.MAX_VALUE)
            )
        }
    }

    @Test
    fun createMusicUid_matchesLegacyUuidFromString() {
        val cases =
            listOf(
                's' to "https://cmcloud139.internal/f/abc/中文路径/01.flac",
                'a' to "album:社团名|||作品名 (CV 测试)",
                'r' to "artist:三橋渡",
                'c' to "artist:circle_test",
                'g' to "genre:ASMR",
                'p' to "playlist:fav",
            )
        for ((ch, key) in cases) {
            val mapped = if (ch == 'c') 'r' else ch
            val legacy =
                org.oxycblt.musikr.Music.UID.fromString(
                    "ua$mapped${java.util.UUID.nameUUIDFromBytes(key.toByteArray())}"
                )!!
            assertEquals("UID mismatch for $ch:$key", legacy, createMusicUid(ch, key))
        }
    }
}

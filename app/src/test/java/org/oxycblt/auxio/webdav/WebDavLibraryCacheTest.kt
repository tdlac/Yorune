/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLibraryCacheTest.kt is part of Auxio.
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
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.BufferedWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.doujin.DoujinMeta
import org.oxycblt.auxio.webdav.doujin.DoujinSection
import org.oxycblt.auxio.webdav.doujin.DoujinSectionKind
import org.oxycblt.musikr.Artist
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.fs.Components
import org.oxycblt.musikr.fs.Format
import org.oxycblt.musikr.fs.Path
import org.oxycblt.musikr.fs.Volume
import org.oxycblt.musikr.tag.Name

class WebDavLibraryCacheTest {

    @Before
    fun setUp() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers
            {
                val raw = firstArg<String>()
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
            }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
        scratchDirs.forEach { it.deleteRecursively() }
    }

    private fun mockSong(
        url: String,
        title: String,
        artistName: String,
        albumName: String,
        track: Int,
        extraMedia: List<ExtraMediaItem> = emptyList(),
        doujinMeta: DoujinMeta? = null,
        lyrics: String? = null,
    ): WebDavSong {
        val album = mockk<WebDavAlbum>(relaxed = true)
        val albumNameObj = mockk<Name.Known>(relaxed = true)
        every { albumNameObj.raw } returns albumName
        every { album.name } returns albumNameObj
        every { album.extraMedia } returns extraMedia
        every { album.doujinMeta } returns doujinMeta

        val artist = mockk<Artist>(relaxed = true)
        val artistNameObj = mockk<Name.Known>(relaxed = true)
        every { artistNameObj.raw } returns artistName
        every { artist.name } returns artistNameObj

        val songNameObj = mockk<Name.Known>(relaxed = true)
        every { songNameObj.raw } returns title

        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns url
        every { uri.path } returns "/dav/$albumName/${"track_$track"}.mp3"

        val path =
            Path(Volume.ThirdParty(uri), Components.parseUnix("/dav/$albumName/track_$track.mp3"))

        return WebDavSong(
            uid = createMusicUid('s', url),
            name = songNameObj,
            track = track,
            uri = uri,
            path = path,
            format = Format.MPEG3,
            size = 10485760L,
            durationMs = 180000L,
            album = album,
            artists = listOf(artist),
            genres = emptyList(),
            bitrateKbps = 320,
            sampleRateHz = 44100,
            modifiedMs = 1700000000000L,
            addedMs = 1700000000000L,
            cover = null,
            lyrics = lyrics,
            albumArtist = artistName,
            genre = "ASMR",
            year = "2026",
            trackNo = track,
            trackTotal = 1000,
            discNo = 1,
            discTotal = 1,
            audioFormat = "MP3",
            comment = null,
            description = null,
            summary = null,
            rjCode = "RJ123456",
            etag = "etag-123456",
        )
    }

    /**
     * filesDir 必须是真实目录：relaxed mock 的 File 内部 path 是 null，`File(mockFile, name)` 直接 NPE；而且换成 mock
     * 之后 passthrough 分支永远走不到，测了等于没测。
     */
    private fun newCache(): WebDavLibraryCache {
        val dir = newTempDir()
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns dir
        return WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
    }

    private fun toBytes(cache: WebDavLibraryCache, library: WebDavLibrary): ByteArray {
        val out = ByteArrayOutputStream()
        cache.writeRecords(BufferedWriter(OutputStreamWriter(out, StandardCharsets.UTF_8)), library)
        return out.toByteArray()
    }

    /** 被测代码按字节读行并报告偏移，测试要用同一个读取器，不能用字符流的 readLine。 */
    private fun lineReader(text: String) = lineReaderOf(text.toByteArray(StandardCharsets.UTF_8))

    private fun lineReaderOf(bytes: ByteArray) = NdJsonLineReader(ByteArrayInputStream(bytes))

    private val scratchDirs = mutableListOf<File>()

    private fun newTempDir(): File =
        java.nio.file.Files.createTempDirectory("lyrics_span_test").toFile().also {
            scratchDirs.add(it)
        }

    private fun fromBytes(cache: WebDavLibraryCache, bytes: ByteArray) =
        cache.readRecords(lineReaderOf(bytes))

    private fun linesOf(bytes: ByteArray): List<String> =
        String(bytes, StandardCharsets.UTF_8).trim().lines()

    @Test
    fun roundTrip_storesExtraMediaOncePerAlbum() {
        val cache = newCache()
        val extras50 =
            (1..50).map { index ->
                val extraUri = mockk<Uri>(relaxed = true)
                every { extraUri.toString() } returns "http://webdav.com/bonus/extra_$index.jpg"
                ExtraMediaItem(
                    name = "extra_$index.jpg",
                    uri = extraUri,
                    type = ExtraMediaItem.MediaType.IMAGE,
                    sizeBytes = 1024L * index,
                    parentDirName = "bonus",
                )
            }

        val songs = ArrayList<Song>(1000)
        for (index in 1..1000) {
            val albumIdx = (index - 1) / 50 + 1
            songs.add(
                mockSong(
                    url = "http://webdav.com/Album_$albumIdx/track_$index.mp3",
                    title = "Track $index",
                    artistName = "Artist 1",
                    albumName = "Album $albumIdx",
                    track = ((index - 1) % 50) + 1,
                    extraMedia = extras50,
                )
            )
        }
        val library =
            WebDavLibrary(
                songs = songs,
                albums = emptyList(),
                artists = emptyList(),
                genres = emptyList(),
            )

        val bytes = toBytes(cache, library)
        val records = linesOf(bytes)

        assertEquals(1 + 20 + 1000, records.size)
        assertTrue(records.first().startsWith("""{"t":"h","v":2,"savedAt":"""))
        assertEquals(20, records.count { it.contains("\"t\":\"a\"") })
        assertTrue(records.none { it.contains("\"extraMedia\"") })

        val albumKeys =
            records
                .filter { it.contains("\"t\":\"a\"") }
                .mapNotNull { NdJson.parseObject(it)["k"] as? String }
                .toSet()
        val songLines = records.filter { it.contains("\"t\":\"s\"") }
        assertEquals(1000, songLines.size)
        for (line in songLines) {
            val obj = NdJson.parseObject(line)
            val ak = obj["ak"] as? String
            assertNotNull(ak)
            assertTrue(albumKeys.contains(ak))
        }

        val parsed = fromBytes(cache, bytes)
        assertNotNull(parsed)
        assertEquals(1000, parsed!!.size)

        val first = parsed.first()
        assertEquals("http://webdav.com/Album_1/track_1.mp3", first.first.url)
        assertEquals("Track 1", first.second.title)
        assertEquals("Album 1", first.second.album)
        assertEquals("RJ123456", first.second.rjCode)
        assertEquals(50, first.first.extraMedia.size)
        assertEquals("extra_1.jpg", first.first.extraMedia[0].name)
        assertEquals(50 * 1024L, first.first.extraMedia[49].sizeBytes)

        val last = parsed.last()
        assertEquals("http://webdav.com/Album_20/track_1000.mp3", last.first.url)
        assertEquals(50, last.first.extraMedia.size)
    }

    @Test
    fun roundTrip_storesDoujinMetaOnTheAlbumLine() {
        val cache = newCache()
        val meta =
            DoujinMeta(
                productId = "RJ294700",
                title = "2周目男友～也难以忍受～",
                sellerCircle = "A-chromatic color",
                origCircle = "A-chromatic color",
                origCircleNormkey = "a-chromaticcolor",
                origCircleId = "RG46142",
                cv = listOf("深川緑"),
                releaseDate = "2020-08-11",
                purchaseDate = "",
                officialPriceJpy = 1980,
                paidJpy = null,
                sections =
                    listOf(
                        DoujinSection(
                            DoujinSectionKind.OTHER,
                            "",
                            "★累计3小时41分钟！\n1周目文件夹(1小时22分) \"quoted\"",
                        )
                    ),
                castNames = listOf("神門怜吾"),
                seriesName = "",
                workType = "音声・ASMR",
                onSale = true,
                circleWorkCount = 2,
            )
        val library =
            WebDavLibrary(
                songs =
                    listOf(
                        mockSong(
                            "http://webdav.com/RJ294700/track_1.mp3",
                            "Track 1",
                            "A-chromatic color",
                            "2周目男友",
                            1,
                            doujinMeta = meta,
                        ),
                        mockSong(
                            "http://webdav.com/RJ294700/track_2.mp3",
                            "Track 2",
                            "A-chromatic color",
                            "2周目男友",
                            2,
                            doujinMeta = meta,
                        ),
                        mockSong(
                            "http://webdav.com/NoMeta/track_1.mp3",
                            "Track 1",
                            "Elsewhere",
                            "无元数据作品",
                            1,
                        ),
                    ),
                albums = emptyList(),
                artists = emptyList(),
                genres = emptyList(),
            )

        val bytes = toBytes(cache, library)
        val records = linesOf(bytes)
        assertEquals(1 + 2 + 3, records.size)
        // The metadata travels on the album line, once per work, and the header stays at v:2 so
        // adding it does not invalidate an existing cache.
        assertTrue(records.first().startsWith("""{"t":"h","v":2,"savedAt":"""))
        val albumLines = records.filter { it.contains("\"t\":\"a\"") }
        assertEquals(1, albumLines.count { it.contains("\"dm\"") })
        assertTrue(albumLines.none { it.contains("\"dm\":null") })

        val parsed = fromBytes(cache, bytes)
        assertNotNull(parsed)
        assertEquals(3, parsed!!.size)
        assertEquals(meta, parsed[0].first.doujinMeta)
        assertEquals(meta, parsed[1].first.doujinMeta)
        assertNull(parsed[2].first.doujinMeta)
    }

    @Test
    fun roundTrip_storesAddedMsOnSongLine() {
        val cache = newCache()
        val library =
            WebDavLibrary(
                songs =
                    listOf(
                        mockSong(
                            "http://webdav.com/Album/track_1.mp3",
                            "Track 1",
                            "Artist 1",
                            "Album",
                            1,
                        ),
                        mockSong(
                            "http://webdav.com/Album/track_2.mp3",
                            "Track 2",
                            "Artist 1",
                            "Album",
                            2,
                        ),
                    ),
                albums = emptyList(),
                artists = emptyList(),
                genres = emptyList(),
            )

        val bytes = toBytes(cache, library)
        val records = linesOf(bytes)

        // 头部仍是 v:2、行数不变：新增 ad 字段不允许触发整库重扫
        assertEquals(1 + 1 + 2, records.size)
        assertTrue(records.first().startsWith("""{"t":"h","v":2,"savedAt":"""))
        val songLines = records.filter { it.contains("\"t\":\"s\"") }
        assertEquals(2, songLines.size)
        assertTrue(songLines.all { it.contains("\"ad\":1700000000000") })

        val parsed = fromBytes(cache, bytes)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.size)
        assertEquals(1700000000000L, parsed[0].first.addedMs!!)
        assertEquals(1700000000000L, parsed[1].first.addedMs!!)
    }

    @Test
    fun legacySongLineWithoutAddedMs_readsAsNull() {
        // 升级前的缓存行没有 ad 字段：读回来必须是 null，由加载方种成当天后补写盘
        val legacy =
            "{\"t\":\"h\",\"v\":2,\"rev\":" +
                WebDavLibraryCache.CURRENT_METADATA_REV +
                ",\"savedAt\":1700000000000}\n" +
                "{\"t\":\"s\",\"url\":\"http://webdav.com/a/01.mp3\",\"name\":\"01.mp3\",\"size\":1000," +
                "\"parentDirName\":\"a\",\"modifiedMs\":1600000000000,\"title\":\"T\",\"artist\":\"A\"," +
                "\"album\":\"AL\",\"durationMs\":180000}\n"

        val parsed = newCache().readRecords(lineReader(legacy))
        assertNotNull(parsed)
        assertEquals(1, parsed!!.size)
        assertNull(parsed[0].first.addedMs)
        assertEquals(1600000000000L, parsed[0].first.modifiedMs)
    }

    @Test
    fun outdatedDoujinLine_staysRenderable_andIsReportedForRefresh() {
        // 2 代 dm：还能渲染，所以原样带进曲库；作品号登记给 loader 去重取那一个 dlsite.json。
        val twoGen =
            "{\"t\":\"h\",\"v\":2,\"rev\":" +
                WebDavLibraryCache.CURRENT_METADATA_REV +
                ",\"savedAt\":1700000000000}\n" +
                "{\"t\":\"a\",\"k\":\"社团|||专辑\",\"e\":[],\"dm\":{\"i\":\"RJ9\",\"t\":\"作品\"," +
                "\"x\":[[\"s\",\"内容紹介\",\"正文\"]],\"z\":2}}\n" +
                "{\"t\":\"s\",\"url\":\"http://webdav.com/a1/01.mp3\",\"name\":\"01.mp3\",\"size\":1000," +
                "\"parentDirName\":\"a1\",\"modifiedMs\":1600000000000,\"title\":\"T\",\"artist\":\"A\"," +
                "\"album\":\"专辑\",\"durationMs\":180000,\"ak\":\"社团|||专辑\"}\n"
        val outdated = mutableSetOf<String>()

        val parsed = newCache().readRecords(lineReader(twoGen), outdated)

        assertNotNull(parsed)
        assertEquals("RJ9", parsed!!.single().first.doujinMeta?.productId)
        assertEquals(setOf("RJ9"), outdated)
    }

    @Test
    fun specialCharacters_surviveRoundTrip() {
        val cache = newCache()
        val nastyTitle = "标题 \"quoted\" \\back\\ \n换行\t制表 [RJ123456] 三橋渡"
        val extraUri = mockk<Uri>(relaxed = true)
        every { extraUri.toString() } returns "http://webdav.com/b%2520onus/台本.pdf"
        val extras =
            listOf(
                ExtraMediaItem(
                    name = "台本 \"A\".pdf",
                    uri = extraUri,
                    type = ExtraMediaItem.MediaType.PDF,
                    sizeBytes = 4096L,
                    parentDirName = "特典",
                )
            )

        val library =
            WebDavLibrary(
                songs =
                    listOf(
                        mockSong(
                            url = "http://webdav.com/a1/01.mp3",
                            title = nastyTitle,
                            artistName = "社团 \"X\" & Y",
                            albumName = "专辑 \\ 1",
                            track = 1,
                            extraMedia = extras,
                        )
                    ),
                albums = emptyList(),
                artists = emptyList(),
                genres = emptyList(),
            )

        val bytes = toBytes(cache, library)
        assertEquals(3, linesOf(bytes).size)

        val parsed = fromBytes(cache, bytes)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.size)
        assertEquals(nastyTitle, parsed[0].second.title)
        assertEquals("专辑 \\ 1", parsed[0].second.album)
        assertEquals(1, parsed[0].first.extraMedia.size)
        assertEquals("特典", parsed[0].first.extraMedia[0].parentDirName)
        assertEquals(
            "http://webdav.com/b%2520onus/台本.pdf",
            parsed[0].first.extraMedia[0].uri.toString(),
        )
    }

    @Test
    fun legacySingleDocument_isDiscarded() {
        val legacy =
            "{" +
                "\"version\":1,\"savedAt\":1700000000000," +
                "\"songs\":[{\"url\":\"http://webdav.com/a1/01.mp3\",\"name\":\"01.mp3\",\"size\":1000," +
                "\"extraMedia\":[{\"name\":\"bonus.jpg\",\"uri\":\"http://webdav.com/a1/bonus.jpg\"," +
                "\"type\":\"IMAGE\",\"size\":500}]}]}"

        assertNull(newCache().readRecords(lineReader(legacy)))
    }

    @Test
    fun prettyPrintedLegacy_isDiscarded() {
        val legacy =
            """
            {
                "version": 1,
                "songs": [
                    {"url": "http://webdav.com/a1/01.mp3", "extraMedia": []}
                ]
            }
            """
                .trimIndent()

        assertNull(newCache().readRecords(lineReader(legacy)))
    }

    @Test
    fun missingHeader_isDiscarded() {
        val songOnly =
            "{\"t\":\"s\",\"url\":\"http://webdav.com/a1/01.mp3\",\"name\":\"01.mp3\",\"size\":1000}"

        assertNull(newCache().readRecords(lineReader(songOnly)))
    }

    @Test
    fun malformedRecord_isDiscarded() {
        val truncated = "{\"t\":\"h\",\"v\":2,\"savedAt\":1700000000000}\n{\"t\":\"s\",\"url\":\n"

        assertNull(newCache().readRecords(lineReader(truncated)))
    }

    @Test
    fun cacheVersion1_isDiscarded() {
        val v1Record =
            "{\"t\":\"h\",\"v\":1,\"savedAt\":1700000000000}\n{\"t\":\"s\",\"url\":\"http://webdav.com/a.mp3\",\"name\":\"a.mp3\",\"size\":100}"
        assertNull(newCache().readRecords(lineReader(v1Record)))
    }

    @Test
    fun loadLibrary_reportsSeededAddedMsForLegacyCache() {
        val tempDir = java.nio.file.Files.createTempDirectory("cache_addedms_test").toFile()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns tempDir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            val cacheFile = File(tempDir, "webdav_library.json")
            cacheFile.writeText(
                "{\"t\":\"h\",\"v\":2,\"rev\":" +
                    WebDavLibraryCache.CURRENT_METADATA_REV +
                    ",\"savedAt\":1700000000000}\n" +
                    "{\"t\":\"s\",\"url\":\"http://webdav.com/a/01.mp3\",\"name\":\"01.mp3\",\"size\":1000," +
                    "\"ak\":\"社|||专\",\"parentDirName\":\"a\",\"modifiedMs\":1600000000000,\"title\":\"T1\"," +
                    "\"artist\":\"A\",\"album\":\"专\",\"durationMs\":180000}\n" +
                    "{\"t\":\"s\",\"url\":\"http://webdav.com/a/02.mp3\",\"name\":\"02.mp3\",\"size\":1000," +
                    "\"ak\":\"社|||专\",\"parentDirName\":\"a\",\"modifiedMs\":1600000000000,\"title\":\"T2\"," +
                    "\"artist\":\"A\",\"album\":\"专\",\"durationMs\":180000,\"ad\":1600000000000}\n"
            )

            val result = runBlocking { cache.loadLibrary() }
            assertNotNull(result.library)
            assertEquals(1, result.seededAddedMsCount)
            val songByUrl = result.library!!.songs.associateBy { it.uri.toString() }
            // 老条目种成当天，已有 ad 的条目原样保留
            val seededMs = songByUrl["http://webdav.com/a/01.mp3"]!!.addedMs
            assertTrue(seededMs > 1600000000000L)
            assertEquals(1600000000000L, songByUrl["http://webdav.com/a/02.mp3"]!!.addedMs)

            // 补写一次盘之后不再有缺口，且种下去的那天被固化、不会二次漂移
            val rewritten = runBlocking {
                cache.saveLibrary(result.library!!)
                cache.loadLibrary()
            }
            assertEquals(0, rewritten.seededAddedMsCount)
            val rewrittenByUrl = rewritten.library!!.songs.associateBy { it.uri.toString() }
            assertEquals(seededMs, rewrittenByUrl["http://webdav.com/a/01.mp3"]!!.addedMs)
            assertEquals(1600000000000L, rewrittenByUrl["http://webdav.com/a/02.mp3"]!!.addedMs)
            assertEquals(1600000000000L, rewritten.library!!.albums.minOf { it.addedMs })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testHasCachedLibrary() {
        val tempDir = java.nio.file.Files.createTempDirectory("cache_test").toFile()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns tempDir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))

            // 1. 文件不存在
            assertFalse(cache.hasCachedLibrary())

            val cacheFile = File(tempDir, "webdav_library.json")

            // 2. 空文件
            cacheFile.writeText("")
            assertFalse(cache.hasCachedLibrary())

            // 3. 只有 header，没有歌曲
            cacheFile.writeText("{\"t\":\"h\",\"v\":2,\"savedAt\":1700000000000}\n")
            assertFalse(cache.hasCachedLibrary())

            // 4. 包含歌曲行
            cacheFile.writeText(
                "{\"t\":\"h\",\"v\":2,\"savedAt\":1700000000000}\n{\"t\":\"s\",\"url\":\"http://example.com/1.mp3\"}\n"
            )
            assertTrue(cache.hasCachedLibrary())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun metadataRevision_marksLegacyCacheOutdated() {
        val tempDir = java.nio.file.Files.createTempDirectory("cache_rev_test").toFile()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns tempDir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            val cacheFile = File(tempDir, "webdav_library.json")

            // 没有任何缓存时不算过期（避免首次扫描被当成旧数据）
            assertFalse(cache.isMetadataOutdated())

            // 老缓存没有 rev 字段 -> 视为版本 0，必须重解析
            cacheFile.writeText(
                "{\"t\":\"h\",\"v\":2,\"savedAt\":1700000000000}\n{\"t\":\"s\",\"url\":\"http://example.com/1.mp3\"}\n"
            )
            assertTrue(cache.isMetadataOutdated())
            assertEquals(0, cache.cachedMetadataRev())

            // 当前版本的头部声明 -> 不需要重解析
            cacheFile.writeText(
                "{\"t\":\"h\",\"v\":2,\"rev\":" +
                    WebDavLibraryCache.CURRENT_METADATA_REV +
                    ",\"savedAt\":1700000000000}\n{\"t\":\"s\",\"url\":\"http://example.com/1.mp3\"}\n"
            )
            assertFalse(cache.isMetadataOutdated())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // ---- 歌词出库：span 定位、懒读与写盘 passthrough ----

    /** 按 span 从整份缓存字节里切出那一段，再走懒读用的同一套反转义。 */
    private fun spanText(bytes: ByteArray, span: LyricsSpan): String {
        val from = span.offset.toInt()
        return unescapeJsonStringBytes(
            bytes.copyOfRange(from, from + span.byteCount),
            span.byteCount,
        )
    }

    private fun writeTempCache(dir: File, bytes: ByteArray): File =
        File(dir, "webdav_library.json").apply { writeBytes(bytes) }

    @Test
    fun readRecords_recordsLyricsSpanInsteadOfTheText() {
        val cache = newCache()
        val lyrics = "第一行\n第二行"
        val url = "http://webdav.com/a/1.flac"
        val song = mockSong(url, "标题", "社团", "专辑", 1, lyrics = lyrics)
        val bytes =
            toBytes(cache, WebDavLibrary(listOf(song), emptyList(), emptyList(), emptyList()))

        val spans = HashMap<String, LyricsSpan>()
        val entries = cache.readRecords(lineReaderOf(bytes), null, spans)

        assertNotNull(entries)
        assertEquals(1, spans.size)
        // 启动路径不再拿到正文：靠 span 去文件里读
        assertNull(entries!!.single().second.lyrics)
        assertEquals(lyrics, spanText(bytes, spans.getValue(url)))
    }

    @Test
    fun lyricsSpanReader_returnsTheStoredText() {
        val cache = newCache()
        val url = "http://webdav.com/a/1.flac"
        val lyrics = "第一行\n第二行" + "あ".repeat(120)
        val song = mockSong(url, "标题", "社团", "专辑", 1, lyrics = lyrics)
        val bytes =
            toBytes(cache, WebDavLibrary(listOf(song), emptyList(), emptyList(), emptyList()))
        val dir = newTempDir()
        try {
            val file = writeTempCache(dir, bytes)
            val spans = HashMap<String, LyricsSpan>()
            FileInputStream(file).use { fis ->
                cache.readRecords(NdJsonLineReader(fis), null, spans)
            }
            val text = LyricsSpanReader(file, spans).use { it.read(url) }
            assertEquals(lyrics, text)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun lyricsSpanReader_failsLoudlyOnAnUnusableSpan() {
        val dir = newTempDir()
        try {
            val file =
                writeTempCache(
                    dir,
                    ("{\"t\":\"h\",\"v\":2}\n{\"t\":\"s\",\"url\":\"u\",\"lyrics\":\"正文\"}\n")
                        .toByteArray(StandardCharsets.UTF_8),
                )
            // 位置表里没有这首歌：是真的没有歌词，null 就够
            LyricsSpanReader(file, emptyMap()).use { assertNull(it.read("没有这首歌")) }
            // 偏移落在文件之外（外部截断、快照过期没被判定出来）：必须抛明确异常，
            // 写盘路径靠它把整次保存失败掉，而不是静默写出一份没有歌词的文件。
            val outOfRange = runCatching {
                LyricsSpanReader(file, mapOf("u" to LyricsSpan(1_000_000L, 6))).use { it.read("u") }
            }
            assertTrue("越界 span 必须抛出", outOfRange.exceptionOrNull() is IllegalStateException)
            // 长度超出文件末尾同理：readFully 读不满就报失败，不能返回半段歌词
            val tooLong = runCatching {
                LyricsSpanReader(file, mapOf("u" to LyricsSpan(24L, 4_000))).use { it.read("u") }
            }
            assertTrue("读不满也必须抛出", tooLong.exceptionOrNull() is IllegalStateException)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * 写盘产出的每一行，span 切出来的正文必须和解析器自己解出来的那个值逐字符相等。
     *
     * 这是整条懒读路径的地基不变量：span 定位走的是自己写的字节游标，值语义却是解析器的。 两者哪天分叉了，用户看到的就是「点开歌词是半句/是别人的」。
     */
    @Test
    fun writeRecords_outputIsWhatTheSpanWalkerExpects() {
        val tricky =
            listOf(
                "普通一行",
                "多行\n第二行\n第三行",
                "带 \"引号\" 和 \\ 反斜杠",
                "制表\t换行\r\n回车",
                "日本語の歌詞 🎉 补充平面",
                "控制字符 \u0001\u001F",
                "里面假装有个键 \"lyrics\":\"假的\"",
                "尾部换行\n",
                "长正文".repeat(400),
            )
        val cache = newCache()
        val library =
            WebDavLibrary(
                tricky.mapIndexed { index, text ->
                    mockSong(
                        url = "http://webdav.com/a/$index.flac",
                        title = "标题 $index",
                        artistName = "社团 A, B",
                        albumName = "专辑 $index",
                        track = index + 1,
                        lyrics = text,
                    )
                },
                emptyList(),
                emptyList(),
                emptyList(),
            )
        val bytes = toBytes(cache, library)
        val lines = String(bytes, StandardCharsets.UTF_8).trim().lines()
        var checked = 0
        for (raw in lines) {
            if (!raw.contains("\"t\":\"s\"")) {
                continue
            }
            val lineBytes = raw.toByteArray(StandardCharsets.UTF_8)
            val out = IntArray(2)
            assertTrue(
                "这一行应该被字节游标认出来",
                topLevelStringFields(lineBytes, lineBytes.size, LYRICS_SCAN_KEYS, out) >= 0,
            )
            assertTrue("这一行应该有歌词位置", out[0] >= 0)
            val viaSpan =
                unescapeJsonStringBytes(lineBytes.copyOfRange(out[0], out[0] + out[1]), out[1])
            // 解析器不带 skipKey 时给出的就是同一个值
            val viaParse = NdJson.parseObject(raw)["lyrics"]
            assertEquals(viaParse, viaSpan)
            checked++
        }
        assertEquals(tricky.size, checked)
    }

    @Test
    fun writeRecords_passthroughKeepsLyricsTheModelDoesNotHold() = runBlocking {
        val url = "http://webdav.com/a/1.flac"
        val lyrics = "从上一版文件搬过来的正文\n第二行"
        val dir = newTempDir()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns dir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))

            // 第一版文件：歌词还在内存里（刚扫描出来的样子）
            val withLyrics = mockSong(url, "标题", "社团", "专辑", 1, lyrics = lyrics)
            writeTempCache(
                dir,
                toBytes(
                    cache,
                    WebDavLibrary(listOf(withLyrics), emptyList(), emptyList(), emptyList()),
                ),
            )
            // 冷启动读回来：内存里没有正文，只有位置
            cache.loadCachedEntries()

            // 写第二版：库对象没有正文，passthrough 必须自己去上一版文件把字节搬过来。
            // 这一步走的是真实临时目录，不是 mockk 的 filesDir——否则 passthrough 分支根本不会被执行。
            val sameUrl = mockSong(url, "标题", "社团", "专辑", 1, lyrics = null)
            cache.saveLibrary(WebDavLibrary(listOf(sameUrl), emptyList(), emptyList(), emptyList()))

            val second = File(dir, "webdav_library.json").readBytes()
            val spans = HashMap<String, LyricsSpan>()
            val entries = cache.readRecords(lineReaderOf(second), null, spans)
            assertNotNull(entries)
            assertTrue("外置歌词模式下主曲库不再内联歌词", spans.isEmpty())
            assertTrue("外置歌词文件应已创建", File(dir, WebDavLibraryCache.LYRICS_FILE_NAME).isFile)
            assertEquals(lyrics, cache.readLyrics(sameUrl))
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * 自愈改过 url、但**没登记对应关系**的那首歌：位置表按 url 记，新 url 查不到旧位置，歌词留在上一版文件里。
     *
     * 钉的是 cache 层的能力边界：它只管字节，新旧网址的对应关系要由持有它的一侧递下来（登记之后走
     * [saveLibrary_carriesLyricsAcrossSelfHealedUrlChange]）。云上改名若自愈根本没认出来，就只能停在这一格。
     *
     * 前提是这次保存整体还留着歌词：整库歌词都要消失的情况由 [saveLibrary_refusesWhenEveryCachedLyricWouldVanish] 拦下，不归这里。
     */
    @Test
    fun writeRecords_urlChangeStrandsCachedLyrics_andReportsTheOrphan() = runBlocking {
        val keptUrl = "http://webdav.com/a/1.flac"
        val oldUrl = "http://webdav.com/b/2.flac"
        val newUrl = "http://webdav.com/b/2.mp3"
        val keptLyrics = "网址没变，这段要搬过去"
        val stranded = "只会留在上一版文件里的正文"
        val dir = newTempDir()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns dir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            val first =
                toBytes(
                    cache,
                    WebDavLibrary(
                        listOf(
                            mockSong(keptUrl, "标题一", "社团", "专辑", 1, lyrics = keptLyrics),
                            mockSong(oldUrl, "标题二", "社团", "专辑", 2, lyrics = stranded),
                        ),
                        emptyList(),
                        emptyList(),
                        emptyList(),
                    ),
                )
            writeTempCache(dir, first)
            cache.loadCachedEntries()
            cache.saveLibrary(
                WebDavLibrary(
                    listOf(
                        mockSong(keptUrl, "标题一", "社团", "专辑", 1, lyrics = null),
                        mockSong(newUrl, "标题二", "社团", "专辑", 2, lyrics = null),
                    ),
                    emptyList(),
                    emptyList(),
                    emptyList(),
                )
            )

            val second = File(dir, "webdav_library.json").readBytes()
            val spans = HashMap<String, LyricsSpan>()
            assertNotNull(cache.readRecords(lineReaderOf(second), null, spans))
            assertTrue("外置歌词模式下主曲库不再内联歌词", spans.isEmpty())
            // 没改网址的那首照旧读得回；改过网址且没登记别名的这首查不到
            assertEquals(keptLyrics, cache.readLyrics(mockSong(keptUrl, "标题一", "社团", "专辑", 1, lyrics = null)))
            assertNull(cache.readLyrics(mockSong(newUrl, "标题二", "社团", "专辑", 2, lyrics = null)))
            // 上一版那个位置本身没坏：按旧 url 仍读得回正文，只是新 url 查不到它，所以它算一个孤儿
            val snapshot = File(dir, "first_snapshot.json").apply { writeBytes(first) }
            val oldSpans = HashMap<String, LyricsSpan>()
            assertNotNull(cache.readRecords(lineReaderOf(first), null, oldSpans))
            LyricsSpanReader(snapshot, oldSpans).use { reader ->
                assertNull("新 url 在旧位置表里查不到", reader.read(newUrl))
                assertEquals(keptLyrics, reader.read(keptUrl))
                // 会被带走的不算孤儿；剩下这个才是改过网址丢下的
                assertEquals(listOf(oldUrl), reader.orphans)
                assertEquals(stranded, reader.read(oldUrl))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * 自愈登记过对应关系之后：正文跟着搬到新网址名下，旧网址不再被当成丢下的歌词。
     *
     * 这是 [writeRecords_urlChangeStrandsCachedLyrics_andReportsTheOrphan] 的另一半——缺口补在持有 对应关系的那一步（播放期
     * `updateSongUrl`），cache 层照旧只管按位置搬字节。
     */
    @Test
    fun saveLibrary_carriesLyricsAcrossSelfHealedUrlChange() = runBlocking {
        val keptUrl = "http://webdav.com/a/1.flac"
        val oldUrl = "http://webdav.com/b/2.flac"
        val newUrl = "http://webdav.com/b/2.mp3"
        val keptLyrics = "网址没变，这段照搬"
        val carried = "自愈改网址也要跟着走的正文\n第二行"
        val dir = newTempDir()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns dir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            val first =
                toBytes(
                    cache,
                    WebDavLibrary(
                        listOf(
                            mockSong(keptUrl, "标题一", "社团", "专辑", 1, lyrics = keptLyrics),
                            mockSong(oldUrl, "标题二", "社团", "专辑", 2, lyrics = carried),
                        ),
                        emptyList(),
                        emptyList(),
                        emptyList(),
                    ),
                )
            writeTempCache(dir, first)
            cache.loadCachedEntries()
            cache.noteUrlAlias(oldUrl, newUrl)
            cache.saveLibrary(
                WebDavLibrary(
                    listOf(
                        mockSong(keptUrl, "标题一", "社团", "专辑", 1, lyrics = null),
                        mockSong(newUrl, "标题二", "社团", "专辑", 2, lyrics = null),
                    ),
                    emptyList(),
                    emptyList(),
                    emptyList(),
                )
            )

            val second = File(dir, "webdav_library.json").readBytes()
            val spans = HashMap<String, LyricsSpan>()
            assertNotNull(cache.readRecords(lineReaderOf(second), null, spans))
            assertTrue("外置歌词模式下主曲库不再内联歌词", spans.isEmpty())
            assertEquals(keptLyrics, cache.readLyrics(mockSong(keptUrl, "标题一", "社团", "专辑", 1, lyrics = null)))
            assertEquals(carried, cache.readLyrics(mockSong(newUrl, "标题二", "社团", "专辑", 2, lyrics = null)))
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * 连续两次改名要折成一跳：登记第二条时指向最旧那一版，否则写盘回查一跳落在中间那版上，位置表里没有它。
     *
     * 中间那一版从来没进过文件，所以不折叠的话这里连歌词都读不回；而单独一次改名（上一条用例）折不出这个坑。
     */
    @Test
    fun saveLibrary_carriesLyricsAcrossTwoConsecutiveSelfHealedRenames() = runBlocking {
        val oldUrl = "http://webdav.com/a/1.flac"
        val middleUrl = "http://webdav.com/a/1.mp3"
        val newUrl = "http://webdav.com/a/001.mp3"
        val lyrics = "改过两次网址的那段正文"
        val dir = newTempDir()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns dir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            val first =
                toBytes(
                    cache,
                    WebDavLibrary(
                        listOf(mockSong(oldUrl, "标题", "社团", "专辑", 1, lyrics = lyrics)),
                        emptyList(),
                        emptyList(),
                        emptyList(),
                    ),
                )
            writeTempCache(dir, first)
            cache.loadCachedEntries()
            cache.noteUrlAlias(oldUrl, middleUrl)
            cache.noteUrlAlias(middleUrl, newUrl)
            cache.saveLibrary(
                WebDavLibrary(
                    listOf(mockSong(newUrl, "标题", "社团", "专辑", 1, lyrics = null)),
                    emptyList(),
                    emptyList(),
                    emptyList(),
                )
            )

            val second = File(dir, "webdav_library.json").readBytes()
            val spans = HashMap<String, LyricsSpan>()
            assertNotNull(cache.readRecords(lineReaderOf(second), null, spans))
            assertTrue("外置歌词模式下主曲库不再内联歌词", spans.isEmpty())
            assertEquals(
                "连续两次改名折叠后，新 URL 必须读得回原歌词",
                lyrics,
                cache.readLyrics(mockSong(newUrl, "标题", "社团", "专辑", 1, lyrics = null)),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 改完网址到写盘之间那一两秒也得读得回正文：不然用户刚点开这首歌，看到的是一片空白。 */
    @Test
    fun readLyrics_fallsBackToTheUrlThisLyricIsActuallyStoredUnder() = runBlocking {
        val oldUrl = "http://webdav.com/a/1.flac"
        val newUrl = "http://webdav.com/a/1.mp3"
        val lyrics = "写在旧网址名下、用新网址点开的那段正文"
        val dir = newTempDir()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns dir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            writeTempCache(
                dir,
                toBytes(
                    cache,
                    WebDavLibrary(
                        listOf(mockSong(oldUrl, "标题", "社团", "专辑", 1, lyrics = lyrics)),
                        emptyList(),
                        emptyList(),
                        emptyList(),
                    ),
                ),
            )
            cache.loadCachedEntries()
            val renamed = mockSong(newUrl, "标题", "社团", "专辑", 1, lyrics = null)
            assertNull("没登记对应关系时就是查不到", cache.readLyrics(renamed))
            cache.noteUrlAlias(oldUrl, newUrl)
            assertEquals(lyrics, cache.readLyrics(renamed))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 别名回查带走的位置要按旧网址销账，否则旧网址会被当成「没搬走的歌词」报成孤儿。 */
    @Test
    fun lyricsSpanReader_aliasFallbackCarriesTheOrphanItResolved() {
        val keptUrl = "http://webdav.com/a/1.flac"
        val oldUrl = "http://webdav.com/b/2.flac"
        val newUrl = "http://webdav.com/b/2.mp3"
        val keptLyrics = "没改网址的那段"
        val stranded = "按别名才能取回的那段"
        val cache = newCache()
        val bytes =
            toBytes(
                cache,
                WebDavLibrary(
                    listOf(
                        mockSong(keptUrl, "标题一", "社团", "专辑", 1, lyrics = keptLyrics),
                        mockSong(oldUrl, "标题二", "社团", "专辑", 2, lyrics = stranded),
                    ),
                    emptyList(),
                    emptyList(),
                    emptyList(),
                ),
            )
        val snapshot = File(newTempDir(), "snapshot.json").apply { writeBytes(bytes) }
        val spans = HashMap<String, LyricsSpan>()
        assertNotNull(cache.readRecords(lineReaderOf(bytes), null, spans))
        LyricsSpanReader(snapshot, spans, mapOf(newUrl to oldUrl)).use { reader ->
            assertEquals(stranded, reader.read(newUrl))
            assertEquals(keptLyrics, reader.read(keptUrl))
            assertEquals("按别名带走的不该再算孤儿", emptyList<String>(), reader.orphans)
        }
    }

    /**
     * 这次保存会把**所有**歌词丢掉时，整次写盘作废：旧文件原样留着，下一轮 debounce 再来。
     *
     * 之所以拦得这么狠：位置表整体坏掉（比对字段名的那类 bug）在外面长得跟「这些歌本来就没歌词」一样， 一旦放行就是 27MB 正文没了，而症状要等用户点开歌词才看得见。
     */
    @Test
    fun saveLibrary_refusesWhenEveryCachedLyricWouldVanish() = runBlocking {
        val oldUrl = "http://webdav.com/a/1.flac"
        val newUrl = "http://webdav.com/a/1.mp3"
        val lyrics = "整库唯一一段正文"
        val dir = newTempDir()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns dir
            val cache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            val first =
                toBytes(
                    cache,
                    WebDavLibrary(
                        listOf(mockSong(oldUrl, "标题", "社团", "专辑", 1, lyrics = lyrics)),
                        emptyList(),
                        emptyList(),
                        emptyList(),
                    ),
                )
            val file = writeTempCache(dir, first)
            cache.loadCachedEntries()
            cache.saveLibrary(
                WebDavLibrary(
                    listOf(mockSong(newUrl, "标题", "社团", "专辑", 1, lyrics = null)),
                    emptyList(),
                    emptyList(),
                    emptyList(),
                )
            )

            assertTrue("该拒绝的一次写盘不能动旧文件", file.readBytes().contentEquals(first))
            assertFalse("拒绝的写盘不该留下临时文件", File(dir, "webdav_library.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeRecords_withoutTheFallbackStillKeepsModelLyrics() {
        val cache = newCache()
        val url = "http://webdav.com/a/1.flac"
        val lyrics = "本轮扫描刚解析出来的正文"
        val song = mockSong(url, "标题", "社团", "专辑", 1, lyrics = lyrics)
        val bytes =
            toBytes(cache, WebDavLibrary(listOf(song), emptyList(), emptyList(), emptyList()))

        val spans = HashMap<String, LyricsSpan>()
        cache.readRecords(lineReaderOf(bytes), null, spans)
        assertEquals(lyrics, spanText(bytes, spans.getValue(url)))
    }

    @Test
    fun topLevelStringFields_ignoresFakeLyricsInsideAnotherValue() {
        // 正文里的引号必须按 JSON 转义，否则这行本身就是非法 JSON，测不出「别被值里的假键骗到」
        val line =
            "{\"t\":\"s\",\"url\":\"http://host/path\",\"description\":\"前置说明 " +
                "\\\"lyrics\\\":\\\"这里是正文，不是键\\\" 后面\",\"lyrics\":\"正文第一行\"}"
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        val out = IntArray(2)
        val found = topLevelStringFields(bytes, bytes.size, LYRICS_SCAN_KEYS, out)
        assertEquals(1, found)
        assertEquals(
            "正文第一行",
            unescapeJsonStringBytes(bytes.copyOfRange(out[0], out[0] + out[1]), out[1]),
        )
    }

    @Test
    fun topLevelStringFields_walksNestedContainersAndBareValues() {
        val line =
            "{\"t\":\"s\",\"e\":[{\"uri\":\"http://h/a.txt\",\"size\":10}],\"dm\":{\"a\":{\"b\":[1,2,{\"c\":\"}\"}]}}" +
                ",\"url\":\"http://h/1.flac\",\"trackNo\":null,\"lyrics\":\"正文\"}"
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        val out = IntArray(4)
        val found = topLevelStringFields(bytes, bytes.size, arrayOf("url", "lyrics"), out)
        // found 数的是命中的键，不是字节；嵌套容器里的同名字段不能算数
        assertTrue("应该正好命中两个键，实际 $found", found == 2)
        assertEquals(
            "http://h/1.flac",
            unescapeJsonStringBytes(bytes.copyOfRange(out[0], out[0] + out[1]), out[1]),
        )
        assertEquals(
            "正文",
            unescapeJsonStringBytes(bytes.copyOfRange(out[2], out[2] + out[3]), out[3]),
        )
    }

    @Test
    fun topLevelStringFields_treatsNonStringLyricsAsAbsent() {
        val line = "{\"t\":\"s\",\"url\":\"http://h/1.flac\",\"lyrics\":null,\"description\":\"d\"}"
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        val out = IntArray(4)
        val found = topLevelStringFields(bytes, bytes.size, arrayOf("url", "lyrics"), out)
        // url 命中、lyrics 是 null：found 只算真正拿到值的键，且必须小于请求的键数
        assertEquals(1, found)
        assertTrue("没拿到的键要保持 -1，实际 ${out[2]}", out[2] < 0)
        assertTrue(out[0] >= 0)
    }

    @Test
    fun topLevelStringFields_rejectsStructurallyBrokenLines() {
        val out = IntArray(2)
        // 歌词正文里的 \" 已按 JSON 转义规则跳过，未收尾的字符串只能整体判定为结构不合
        val bytes = "{\"t\":\"s\",\"lyrics\":\"正文 \\\" 还在继续".toByteArray(StandardCharsets.UTF_8)
        assertTrue(topLevelStringFields(bytes, bytes.size, LYRICS_SCAN_KEYS, out) < 0)
        val notAnObject = "[1,2,3]".toByteArray(StandardCharsets.UTF_8)
        assertTrue(topLevelStringFields(notAnObject, notAnObject.size, LYRICS_SCAN_KEYS, out) < 0)
    }

    @Test
    fun topLevelStringFields_lastDuplicateKeyWinsLikeTheParser() {
        val line = "{\"t\":\"s\",\"lyrics\":\"第一份\",\"lyrics\":\"第二份\"}"
        val bytes = line.toByteArray(StandardCharsets.UTF_8)
        val out = IntArray(2)
        topLevelStringFields(bytes, bytes.size, LYRICS_SCAN_KEYS, out)
        // LinkedHashMap 放重复键也是后者覆盖前者，两边必须取同一份
        assertEquals(
            "第二份",
            unescapeJsonStringBytes(bytes.copyOfRange(out[0], out[0] + out[1]), out[1]),
        )
    }

    @Test
    fun multiLineLyric_spanValueEqualsParseValue() {
        val raw = "线一\n线二\r\n线三\t制表符 \"引号\" \u0001反控制字符\\反斜杠 日本語 🎉补充平面"
        val escaped = NdJson.quote(raw).trim('"')
        val bytes = escaped.toByteArray(StandardCharsets.UTF_8)
        val out = IntArray(2)
        // 直接按「整段就是值」来定位：把字节包成一行合法记录再扫，走的还是同一套转义规则
        val line = "{\"t\":\"s\",\"lyrics\":\"$escaped\"}".toByteArray(StandardCharsets.UTF_8)
        assertEquals(1, topLevelStringFields(line, line.size, LYRICS_SCAN_KEYS, out))
        val viaSpan = unescapeJsonStringBytes(line.copyOfRange(out[0], out[0] + out[1]), out[1])
        val viaParse = NdJson.parseObject(String(line, StandardCharsets.UTF_8), null)["lyrics"]
        assertEquals(viaParse, viaSpan)
        assertEquals(raw, viaSpan)
        assertTrue(bytes.isNotEmpty())
    }

    @Test
    fun firstLineOf300KBLyric_isLocated() {
        val lyric = "あ".repeat(100 * 1024) // UTF-8 三字节 → 正文正好 300KB，字节数与字符数必然不同
        val second = "{\"t\":\"s\",\"url\":\"b\",\"lyrics\":\"$lyric\"}"
        val text =
            "{\"t\":\"h\",\"v\":2,\"savedAt\":1700000000000,\"rev\":2}\n" +
                "{\"t\":\"s\",\"url\":\"a\",\"lyrics\":\"$lyric\"}\n" +
                second
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val spans = HashMap<String, LyricsSpan>()
        val entries = newCache().readRecords(lineReaderOf(bytes), null, spans)
        assertNotNull(entries)
        assertEquals(lyric, spanText(bytes, spans.getValue("a")))
        assertEquals(300 * 1024, spans.getValue("a").byteCount)
        // 把第二行的收尾切掉：解析器判定整份缓存不可用，位置表里也不该收下这首只读了一半的歌
        val truncated = bytes.copyOfRange(0, bytes.size - 8)
        val partial = HashMap<String, LyricsSpan>()
        assertNull(newCache().readRecords(lineReaderOf(truncated), null, partial))
        assertEquals(setOf("a"), partial.keys)
    }

    @Test
    fun lineReader_keepsOffsetsWhenTheNewlineSitsOnABufferEdge() {
        // 读取器每 64KB 换一次缓冲：收尾换行正好落在缓冲最后一字节时，本窗口扫不到它，
        // 必须靠下一窗口继续找——差一个字节就会把一行读成两行，span 偏移跟着一起错。
        for (drift in -1..1) {
            val newlineAt = 64 * 1024 - 1 + drift
            val head = "{\"t\":\"h\",\"v\":2}\n"
            val prefix = "{\"t\":\"s\",\"url\":\"u\",\"lyrics\":\""
            val suffix = "\"}"
            val lyric = "A".repeat(newlineAt - head.length - prefix.length - suffix.length)
            val text = head + prefix + lyric + suffix + "\n"
            val reader =
                NdJsonLineReader(ByteArrayInputStream(text.toByteArray(StandardCharsets.UTF_8)))
            // 第一行从 0 起；head 自己已经含收尾换行，所以第二行的起点就是 head.length，别再 +1
            assertEquals(0L, reader.readLine()!!.startOffset)
            val line = reader.readLine()
            assertNotNull("换行在第 $newlineAt 个字节时应该读得出第二行", line)
            assertEquals(head.length.toLong(), line!!.startOffset)
            assertEquals(newlineAt - head.length, line.bytes.size)
            assertNull(reader.readLine())
        }
    }

    @Test
    fun readLyrics_fallsBackToTheCacheFileAfterAColdLoad() = runBlocking {
        val cache = newCache()
        val url = "http://webdav.com/a/1.flac"
        val lyrics = "冷启动只留位置\n这一行要按 span 读回来"
        val song = mockSong(url, "标题", "社团", "专辑", 1, lyrics = lyrics)
        val bytes =
            toBytes(cache, WebDavLibrary(listOf(song), emptyList(), emptyList(), emptyList()))
        val dir = newTempDir()
        try {
            val context = mockk<Context>(relaxed = true)
            every { context.filesDir } returns dir
            every { context.getString(any()) } returns ""
            val fileCache = WebDavLibraryCache(context, mockk<WebDavSettings>(relaxed = true))
            writeTempCache(dir, bytes)

            // 冷启动：条目里没有正文
            val entries = fileCache.loadCachedEntries()
            assertNull(entries.single().second.lyrics)
            // 懒读：按 span 从同一份文件取回原文
            val withoutLyrics = mockSong(url, "标题", "社团", "专辑", 1, lyrics = null)
            assertEquals(lyrics, fileCache.readLyrics(withoutLyrics))
            // 内存里已经有了（本轮扫描/解析产出）就直接用，不再碰文件
            assertEquals(lyrics, fileCache.readLyrics(song))
            // 缓存里没有这首歌：返回 null，不抛
            assertNull(
                fileCache.readLyrics(mockSong("http://webdav.com/a/缺失.flac", "标题", "社团", "专辑", 2))
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 逐字符走一遍转义形态，只收真正的 `\uXXXX`；`\\u0041` 是字面反斜杠加文本，不算。 */
    private fun unicodeEscapes(quoted: String): List<Int> {
        val codes = ArrayList<Int>()
        var pos = 0
        while (pos + 5 < quoted.length) {
            if (quoted[pos] != '\\') {
                pos++
                continue
            }
            if (quoted[pos + 1] != 'u') {
                pos += 2
                continue
            }
            codes.add(quoted.substring(pos + 2, pos + 6).toInt(16))
            pos += 6
        }
        return codes
    }

    @Test
    fun quote_writesUnicodeEscapesOnlyForControlCharacters() {
        val samples =
            listOf(
                "日本語の歌詞",
                "中文标题·全年龄",
                "Émoji 🎉 补充平面",
                "العربية",
                "\u0001\u001B\u0008\b\t\n\r",
                '\\'.toString() + "u4e00 字面反斜杠",
            )
        for (sample in samples) {
            val quoted = NdJson.quote(sample)
            for (code in unicodeEscapes(quoted)) {
                assertTrue("$sample 写出了高位转义，码位 $code", code <= 0x1F)
            }
            // 写出的是转义形态的 UTF-8 字节，懒读那条回环必须原样还原
            val body = quoted.removeSurrounding("\"")
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            assertEquals(sample, unescapeJsonStringBytes(bytes, bytes.size))
        }
    }

    @Test
    fun unescapeJsonStringBytes_rejectsHighUnicodeEscape() {
        // 外部脚本（json.dumps 的 ensure_ascii=True）会把汉字写成 \u4e00，回环里会被洗成 '?'：必须拒收
        val value = '\\'.toString() + "u4e00" + '\\'.toString() + "u671f"
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val error =
            assertThrows(IllegalStateException::class.java) {
                unescapeJsonStringBytes(bytes, bytes.size)
            }
        assertTrue("${error.message}", error.message!!.contains("u4e00"))
    }

    @Test
    fun unescapeJsonStringBytes_acceptsControlEscapesAndLiteralBackslashU() {
        val value = '\\'.toString() + "u001b文字 " + '\\'.toString() + '\\'.toString() + "u0041"
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        assertEquals("\u001B文字 " + '\\' + "u0041", unescapeJsonStringBytes(bytes, bytes.size))
    }

    @Test
    fun parseTypedKeepsNumbersAsNumbersAndStringsAsStrings() {
        val text =
            """{"schema":2,"price":1100,"ratio":0.5,"code":"0123","on":true,"list":[1,"2"]}"""
        val map = NdJson.parseTyped(text) as Map<*, *>
        assertEquals(2L, map["schema"])
        assertEquals(1100L, map["price"])
        assertEquals(0.5, map["ratio"] as Double, 0.0)
        // 看起来像数字的字符串仍是字符串：作品号、目录名里的前导零不能被洗掉
        assertEquals("0123", map["code"])
        assertEquals(true, map["on"])
        assertEquals(listOf(1L, "2"), map["list"])
        // 缓存那条路照旧把数字读成字符串，两套约定互不影响
        assertEquals("2", (NdJson.parse(text) as Map<*, *>)["schema"])
        assertEquals("2", NdJson.parseObject(text)["schema"])
    }

    @Test
    fun roundTrip_storesCoverStampAndDoujinStamp_andCompatWithLegacyCache() {
        val cache = newCache()
        val song = mockSong("http://webdav.com/RJ294700/track_1.mp3", "Track 1", "A", "Album", 1)
        val stampedCover = WebDavCover("http://webdav.com/RJ294700/cover.jpg", stamp = "etag-c1")
        val album = song.album as WebDavAlbum
        every { album.doujinStamp } returns "etag-d1"
        song.cover = stampedCover

        val library =
            WebDavLibrary(
                songs = listOf(song),
                albums = listOf(album),
                artists = emptyList(),
                genres = emptyList(),
            )
        val bytes = toBytes(cache, library)
        val records = linesOf(bytes)
        assertTrue(records.any { it.contains("\"t\":\"a\"") && it.contains("\"ds\":\"etag-d1\"") })
        assertTrue(records.any { it.contains("\"t\":\"s\"") && it.contains("\"cs\":\"etag-c1\"") })

        val parsed = fromBytes(cache, bytes)
        assertNotNull(parsed)
        assertEquals("etag-c1", parsed!!.single().first.coverStamp)
        assertEquals("etag-d1", parsed.single().first.doujinStamp)

        // 缺少 cs / ds 的老缓存仍可正常读取且字段为 null
        val legacy =
            "{\"t\":\"h\",\"v\":2,\"rev\":" +
                WebDavLibraryCache.CURRENT_METADATA_REV +
                ",\"savedAt\":1700000000000}\n" +
                "{\"t\":\"a\",\"k\":\"A|||Album\",\"e\":[]}\n" +
                "{\"t\":\"s\",\"url\":\"http://webdav.com/RJ294700/track_1.mp3\",\"ak\":\"A|||Album\"," +
                "\"name\":\"track_1.mp3\",\"size\":1000,\"parentDirName\":\"RJ294700\"," +
                "\"modifiedMs\":1600000000000,\"coverUrl\":\"http://webdav.com/RJ294700/cover.jpg\"," +
                "\"title\":\"T\",\"artist\":\"A\",\"album\":\"Album\",\"durationMs\":180000}\n"
        val legacyParsed = cache.readRecords(lineReader(legacy))
        assertNotNull(legacyParsed)
        assertNull(legacyParsed!!.single().first.coverStamp)
        assertNull(legacyParsed.single().first.doujinStamp)
    }

    @Test
    fun multiSourceCache_projectsAllowedModesAndPreservesUnreplacedSources() = runBlocking {
        val dir = newTempDir()
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns dir
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.backendMode } returns RemoteBackendMode.CLOUD139
        val cache = WebDavLibraryCache(context, settings)

        val cloudSong =
            mockSong(
                url = "https://cmcloud139.internal/f/123/Circle/WorkA/01.mp3",
                title = "Cloud Track",
                artistName = "Artist A",
                albumName = "Album A",
                track = 1,
                lyrics = "[00:01.00]cloud lyric",
            )
        val quarkSong =
            mockSong(
                url = "https://quarkdrive.internal/f/fid999/Circle/WorkB/01.flac",
                title = "Quark Track",
                artistName = "Artist B",
                albumName = "Album B",
                track = 1,
                lyrics = "[00:02.00]quark lyric",
            )
        cache.saveLibrary(
            WebDavLibrary(
                songs = listOf(cloudSong, quarkSong),
                albums = listOf(cloudSong.album as WebDavAlbum, quarkSong.album as WebDavAlbum),
                artists = emptyList(),
                genres = emptyList(),
            )
        )
        assertNull(cache.cachedBackendMode())
        assertFalse(cache.isCacheBackendMismatch())
        assertTrue(cache.hasCachedLibrary(setOf(RemoteBackendMode.CLOUD139)))
        assertTrue(cache.hasCachedLibrary(setOf(RemoteBackendMode.QUARK)))
        assertFalse(cache.hasCachedLibrary(setOf(RemoteBackendMode.SMB)))

        // 按源投影加载：仅选移动云盘时只出 1 首，且不抹除磁盘上的夸克缓存
        val cloudOnly = cache.loadLibrary(allowedModes = setOf(RemoteBackendMode.CLOUD139)).library
        assertNotNull(cloudOnly)
        assertEquals(1, cloudOnly!!.songs.size)
        assertEquals("https://cmcloud139.internal/f/123/Circle/WorkA/01.mp3", cloudOnly.songs.single().uri.toString())

        // 仅替换保存 QUARK 时，磁盘上的 CLOUD139 歌曲与歌词必须完整保留
        val quarkSong2 =
            mockSong(
                url = "https://quarkdrive.internal/f/fid888/Circle/WorkB/02.flac",
                title = "Quark Track 2",
                artistName = "Artist B",
                albumName = "Album B",
                track = 2,
                lyrics = null,
            )
        cache.saveLibrary(
            WebDavLibrary(
                songs = listOf(quarkSong2),
                albums = listOf(quarkSong2.album as WebDavAlbum),
                artists = emptyList(),
                genres = emptyList(),
            ),
            replacedModes = setOf(RemoteBackendMode.QUARK),
        )

        val bothMap = cache.loadCachedMap()
        assertEquals(2, bothMap.size)
        assertTrue(bothMap.containsKey("https://cmcloud139.internal/f/123/Circle/WorkA/01.mp3"))
        assertTrue(bothMap.containsKey("https://quarkdrive.internal/f/fid888/Circle/WorkB/02.flac"))
        assertEquals("[00:01.00]cloud lyric", cache.readLyrics(cloudSong))

        // 仅清除 QUARK 缓存，CLOUD139 依然完好
        cache.clearCacheForMode(RemoteBackendMode.QUARK)
        assertFalse(cache.hasCachedLibrary(setOf(RemoteBackendMode.QUARK)))
        assertTrue(cache.hasCachedLibrary(setOf(RemoteBackendMode.CLOUD139)))
        assertEquals(
            "https://cmcloud139.internal/f/123/Circle/WorkA/01.mp3",
            cache.loadCachedMap().keys.single(),
        )
    }

    @Test
    fun quarkBackendMode_singleSourceMetadataWorks() = runBlocking {
        val dir = newTempDir()
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns dir
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.backendMode } returns RemoteBackendMode.QUARK
        val cache = WebDavLibraryCache(context, settings)

        val quarkSong =
            mockSong(
                url = "https://quarkdrive.internal/f/fid999/Circle/Work/01.flac",
                title = "Track 1",
                artistName = "Artist",
                albumName = "Album",
                track = 1,
                lyrics = "[00:01.00]quark lyric",
            )
        cache.saveLibrary(
            WebDavLibrary(
                songs = listOf(quarkSong),
                albums = listOf(quarkSong.album as WebDavAlbum),
                artists = emptyList(),
                genres = emptyList(),
            )
        )
        assertEquals(RemoteBackendMode.QUARK, cache.cachedBackendMode())
        assertFalse(cache.isCacheBackendMismatch())
        assertTrue(cache.hasCachedLibrary())
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavScannerTest.kt is part of Auxio.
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
import io.mockk.unmockkAll
import java.io.InputStream
import java.util.Collections
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlPullParserFactory

/**
 * 纯 JVM 单元测试：用 MockK 替换 OkHttpClient 与 XmlPullParserFactory，
 * 使 PROPFIND XML 解析、路径解码与文件分类可在无 Robolectric 环境下验证。
 */
class WebDavScannerTest {
    private class XmlState {
        var reader: XMLStreamReader? = null
        var event: Int = XmlPullParser.START_DOCUMENT
        var name: String? = null
        var text: String = ""
    }

    @Before
    fun setUp() {
        mockXmlParserFactory()
        mockUriParsing()
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun propfindMultiNamespacesParsedAndSelfEntryFiltered() {
        // 同一份 PROPFIND 响应混用 D: / d: / dav: / 默认命名空间，且包含目录自身条目
        val xml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop>
                <D:status>HTTP/1.1 200 OK</D:status></D:propstat>
              </D:response>
              <d:response xmlns:d="DAV:">
                <d:href>/dav/01.mp3</d:href>
                <d:propstat><d:prop>
                  <d:getcontentlength>1234</d:getcontentlength>
                  <d:getetag>"etag-1"</d:getetag>
                  <d:getlastmodified>Mon, 12 Jan 2026 08:30:00 GMT</d:getlastmodified>
                </d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat>
              </d:response>
              <dav:response xmlns:dav="DAV:">
                <dav:href>/dav/02.flac</dav:href>
                <dav:propstat><dav:prop>
                  <dav:getcontentlength>5678</dav:getcontentlength>
                  <dav:getetag>'etag-2'</dav:getetag>
                </dav:prop><dav:status>HTTP/1.1 200 OK</dav:status></dav:propstat>
              </dav:response>
              <response xmlns="DAV:">
                <href>/dav/03.m4a</href>
                <propstat><prop><getcontentlength>90</getcontentlength></prop>
                <status>HTTP/1.1 200 OK</status></propstat>
              </response>
            </D:multistatus>
            """
                .trimIndent()

        val (result, requests) = scanWith { 207 to xml }

        assertEquals(1, requests.size)
        assertEquals("PROPFIND", requests.single().method)
        assertEquals("1", requests.single().header("Depth"))
        assertEquals("http://example.com/dav/", requests.single().url.toString())

        assertFalse(result.truncated)
        assertEquals(listOf("01.mp3", "02.flac", "03.m4a"), result.files.map { it.name })
        assertEquals(1234L, result.files[0].size)
        assertEquals("etag-1", result.files[0].etag)
        assertEquals(
            WebDavScanner.parseWebDavDate("Mon, 12 Jan 2026 08:30:00 GMT"),
            result.files[0].modifiedMs,
        )
        assertEquals(5678L, result.files[1].size)
        assertEquals("etag-2", result.files[1].etag)
        assertEquals(90L, result.files[2].size)
        assertNull(result.files[2].etag)
    }

    @Test
    fun propfindChineseAndJapaneseEncodedPathsDecoded() {
        val xml =
            multistatus(
                entry("/dav/%E4%B8%AD%E6%96%87%E4%B8%93%E8%BE%91/01.flac", length = 100L),
                entry(
                    "/dav/%E6%97%A5%E6%9C%AC%E8%AA%9E%E3%82%A2%E3%83%AB%E3%83%90%E3%83%A0/02.mp3",
                    length = 200L,
                ),
                entry("/dav/%E5%8D%95%E6%9B%B2.mp3", length = 300L),
            )

        val (result, _) = scanWith { 207 to xml }

        assertEquals(
            listOf("01.flac", "02.mp3", "单曲.mp3"),
            result.files.map { it.name },
        )
        assertEquals(
            listOf("中文专辑", "日本語アルバム", ""),
            result.files.map { it.parentDirName },
        )
        assertEquals(
            listOf("/中文专辑/01.flac", "/日本語アルバム/02.mp3", "/单曲.mp3"),
            result.files.map { it.path },
        )
        assertEquals(
            "http://example.com/dav/%E4%B8%AD%E6%96%87%E4%B8%93%E8%BE%91/01.flac",
            result.files[0].url,
        )
    }

    @Test
    fun propfindCollectionEntriesRecurseAndExcludeSelf() {
        val rootXml =
            multistatus(
                entry("/dav/", collection = true),
                entry("/dav/CD1/", collection = true),
                entry("/dav/root.mp3", length = 10L),
            )
        val subXml =
            multistatus(
                entry("/dav/CD1/", collection = true),
                entry("/dav/CD1/track.flac", length = 20L),
                entry("/dav/CD1/cover.jpg", length = 30L, etag = "\"cover-etag\""),
            )

        val (result, requests) = scanWith { url ->
            if (url == "http://example.com/dav/CD1/") 207 to subXml else 207 to rootXml
        }

        assertEquals(
            setOf("http://example.com/dav/", "http://example.com/dav/CD1/"),
            requests.map { it.url.toString() }.toSet(),
        )
        assertEquals(2, result.files.size)
        val track = result.files.first { it.name == "track.flac" }
        assertEquals("CD1", track.parentDirName)
        assertEquals("/CD1/track.flac", track.path)
        assertEquals("http://example.com/dav/CD1/cover.jpg", track.coverUrl)
        assertEquals("cover-etag", track.coverStamp)
        val rootTrack = result.files.first { it.name == "root.mp3" }
        assertEquals("", rootTrack.parentDirName)
        assertNull(rootTrack.coverUrl)
    }

    @Test
    fun audioAndZipExtensionsClassifiedCaseInsensitively() {
        val names =
            listOf(
                "01.mp3",
                "02.flac",
                "03.m4a",
                "04.aac",
                "05.ogg",
                "06.opus",
                "07.wav",
                "08.wma",
                "09.ape",
                "10.alac",
                "11.ZIP",
                "16.MP3",
            )
        val ignored = listOf("12.7z", "13.rar", "14.tar.gz", "15.flac.bak")
        val xml =
            multistatus(
                *(names + ignored).map { entry("/dav/$it", length = 100L) }.toTypedArray()
            )

        val (result, _) = scanWith { 207 to xml }

        assertEquals(names, result.files.map { it.name })
        assertTrue(result.files.any { it.name == "11.ZIP" })
        assertTrue(result.files.any { it.name == "16.MP3" })
    }

    @Test
    fun coverPriorityBestCoverAndStampAndExtraImages() {
        mockUriParsing()
        val xml =
            multistatus(
                entry("/dav/01.flac", length = 100L),
                entry("/dav/folder.jpg", length = 200L),
                entry("/dav/front.jpeg", length = 300L),
                entry("/dav/cover.png", length = 400L, etag = "\"cover-etag\""),
                entry("/dav/illust_01.webp", length = 4321L),
            )

        val (result, _) = scanWith { 207 to xml }

        val audio = result.files.single()
        assertEquals("http://example.com/dav/cover.png", audio.coverUrl)
        assertEquals("cover-etag", audio.coverStamp)
        assertEquals(1, audio.extraMedia.size)
        assertEquals("illust_01.webp", audio.extraMedia.single().name)
        assertEquals(4321L, audio.extraMedia.single().sizeBytes)
        assertEquals(ExtraMediaItem.MediaType.IMAGE, audio.extraMedia.single().type)
    }

    @Test
    fun videoAndDocumentExtensionsBecomeExtras() {
        mockUriParsing()
        val xml =
            multistatus(
                entry("/dav/01.flac", length = 100L),
                entry("/dav/pv.mp4", length = 200L),
                entry("/dav/movie.MKV", length = 300L),
                entry("/dav/booklet.pdf", length = 400L),
                entry("/dav/lyrics.txt", length = 500L),
                entry("/dav/subtitle.srt", length = 600L),
                entry("/dav/.DS_Store", length = 700L),
            )

        val (result, _) = scanWith { 207 to xml }

        val extras = result.files.single().extraMedia
        assertEquals(4, extras.size)
        assertEquals(
            listOf(
                "pv.mp4" to ExtraMediaItem.MediaType.VIDEO,
                "movie.MKV" to ExtraMediaItem.MediaType.VIDEO,
                "booklet.pdf" to ExtraMediaItem.MediaType.PDF,
                "lyrics.txt" to ExtraMediaItem.MediaType.TXT,
            ),
            extras.map { it.name to it.type },
        )
    }

    @Test
    fun subtitleAndHiddenFilesAreIgnored() {
        mockUriParsing()
        val xml =
            multistatus(
                entry("/dav/track.flac", length = 100L),
                entry("/dav/track.srt", length = 200L),
                entry("/dav/track.ass", length = 200L),
                entry("/dav/track.vtt", length = 200L),
                entry("/dav/track.lrc", length = 200L),
                entry("/dav/.DS_Store", length = 10L),
                entry("/dav/.nomedia", length = 0L),
                entry("/dav/.hidden", length = 10L),
                entry("/dav/readme.md", length = 10L),
            )

        val (result, _) = scanWith { 207 to xml }

        assertEquals(1, result.files.size)
        assertEquals("track.flac", result.files.single().name)
        assertTrue(result.files.single().extraMedia.isEmpty())
    }

    @Test
    fun specialCharactersInHrefAreResolvedSafely() {
        val xml =
            multistatus(
                entry("/dav/A%23B.mp3", length = 1L),
                entry("/dav/C%3FD.flac", length = 1L),
                entry("/dav/E%26F.wav", length = 1L),
                entry("/dav/Tom&amp;Jerry.aac", length = 1L),
                entry("/dav/G%2BH.ogg", length = 1L),
                entry("/dav/raw+plus.m4a", length = 1L),
                entry("/dav/Hello%20World.mp3", length = 1L),
                entry("/dav/100%2520track.flac", length = 1L),
            )

        val (result, _) = scanWith { 207 to xml }

        assertEquals(
            listOf(
                "A#B.mp3",
                "C?D.flac",
                "E&F.wav",
                "Tom&Jerry.aac",
                "G H.ogg",
                "raw plus.m4a",
                "Hello World.mp3",
                "100 track.flac",
            ),
            result.files.map { it.name },
        )
        assertEquals(
            "http://example.com/dav/A%23B.mp3",
            result.files.first { it.name == "A#B.mp3" }.url,
        )
        assertEquals(
            "http://example.com/dav/C%3FD.flac",
            result.files.first { it.name == "C?D.flac" }.url,
        )
        assertEquals(
            "http://example.com/dav/Hello%20World.mp3",
            result.files.first { it.name == "Hello World.mp3" }.url,
        )
    }

    @Test
    fun malformedXmlInProbeReturnsNullInsteadOfCrashing() {
        val broken =
            """<?xml version="1.0" encoding="utf-8"?>
            |<D:multistatus xmlns:D="DAV:"><D:response><D:href>/dav/01.mp3</D:href>
            """
                .trimMargin()

        val (extras, _) = probeWith(responseFor = { 207 to broken })
        assertTrue(extras.isNullOrEmpty())
        val (scanExtras, _) =
            probeWith(albumUrl = "http://example.com/dav/album") {
                207 to "<D:multistatus xmlns:D=\"DAV:\"><D:response>"
            }
        assertTrue(scanExtras.isNullOrEmpty())
    }

    @Test
    fun emptyAndNonMultiStatusResponsesReturnEmpty() {
        val emptyXml = "<D:multistatus xmlns:D=\"DAV:\"/>"
        val (emptyResult, _) = scanWith { 207 to emptyXml }
        assertFalse(emptyResult.truncated)
        assertTrue(emptyResult.files.isEmpty())

        val (forbiddenResult, _) = scanWith { 403 to "" }
        assertFalse(forbiddenResult.truncated)
        assertTrue(forbiddenResult.files.isEmpty())

        val (probeExtras, _) = probeWith(responseFor = { 207 to emptyXml })
        assertEquals(emptyList<ExtraMediaItem>(), probeExtras)
    }

    @Test
    fun probeAlbumExtraMediaFiltersAndSortsExtras() {
        mockUriParsing()
        val rootXml =
            multistatus(
                entry("/dav/album/", collection = true),
                entry("/dav/album/01.flac", length = 100L),
                entry("/dav/album/cover.jpg", length = 200L),
                entry("/dav/album/booklet.pdf", length = 300L),
                entry("/dav/album/illust.png", length = 400L),
                entry("/dav/album/pv.mp4", length = 500L),
                entry("/dav/album/sub.srt", length = 600L),
                entry("/dav/album/%E7%89%B9%E5%85%B8/", collection = true),
            )
        val bonusXml =
            multistatus(
                entry("/dav/album/%E7%89%B9%E5%85%B8/", collection = true),
                entry("/dav/album/%E7%89%B9%E5%85%B8/bonus.mkv", length = 700L),
                entry("/dav/album/%E7%89%B9%E5%85%B8/scan.jpg", length = 800L),
                entry("/dav/album/%E7%89%B9%E5%85%B8/02.mp3", length = 900L),
            )
        val albumUrl = "http://example.com/dav/album"

        val (extras, requests) =
            probeWith(albumUrl = albumUrl) { url ->
                if (url == "$albumUrl/%E7%89%B9%E5%85%B8/") 207 to bonusXml else 207 to rootXml
            }

        assertNotNull(extras)
        assertEquals(
            listOf("booklet.pdf", "illust.png", "scan.jpg", "bonus.mkv", "pv.mp4"),
            extras!!.map { it.name },
        )
        assertEquals(
            listOf(
                ExtraMediaItem.MediaType.PDF,
                ExtraMediaItem.MediaType.IMAGE,
                ExtraMediaItem.MediaType.IMAGE,
                ExtraMediaItem.MediaType.VIDEO,
                ExtraMediaItem.MediaType.VIDEO,
            ),
            extras.map { it.type },
        )
        assertEquals("", extras.first { it.name == "booklet.pdf" }.parentDirName)
        assertEquals("特典", extras.first { it.name == "scan.jpg" }.parentDirName)
        assertEquals("特典", extras.first { it.name == "bonus.mkv" }.parentDirName)
        assertEquals(
            setOf("$albumUrl/", "$albumUrl/%E7%89%B9%E5%85%B8/"),
            requests.map { it.url.toString() }.toSet(),
        )
    }

    @Test
    fun selectExplicitCoverOnlyRecognizesConventionNames() {
        val scanner = WebDavScanner()
        assertNull(scanner.selectExplicitCover(listOf("u0" to "illust_01.png")))
        assertNull(scanner.selectExplicitCover(emptyList()))
        assertEquals("u1", scanner.selectExplicitCover(listOf("u1" to "Cover.JPG")))
        assertEquals("u2", scanner.selectExplicitCover(listOf("u2" to "folder.png")))
        assertEquals("u3", scanner.selectExplicitCover(listOf("u3" to "front.jpeg")))
        assertEquals(
            "c",
            scanner.selectExplicitCover(listOf("f" to "folder.jpg", "c" to "cover.png")),
        )
    }

    @Test
    fun inheritAncestorCoversRespectsOwnCoverDepthCapAndRootStop() {
        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        val rootCover = "$root/cover.jpg"
        val albumCover = "$root/RJ000001/cover.jpg"
        val ownCover = "$root/RJ000001/正篇/own.jpg"
        val results =
            mutableListOf(
                WebDavFileInfo(
                    url = "$root/RJ000001/正篇/Track1.wav",
                    name = "Track1.wav",
                    size = 1L,
                    parentDirName = "正篇",
                ),
                WebDavFileInfo(
                    url = "$root/RJ000001/正篇/Track2.wav",
                    name = "Track2.wav",
                    size = 1L,
                    parentDirName = "正篇",
                    coverUrl = ownCover,
                ),
                WebDavFileInfo(
                    url = "$root/RJ000001/a/b/c/d/e/Track3.wav",
                    name = "Track3.wav",
                    size = 1L,
                    parentDirName = "e",
                ),
            )

        scanner.inheritAncestorCovers(root, mapOf(root to rootCover, "$root/RJ000001" to albumCover), results)

        assertEquals(albumCover, results[0].coverUrl)
        assertEquals(ownCover, results[1].coverUrl)
        assertNull(results[2].coverUrl)
    }

    @Test
    fun attachDoujinSidecarsAndBuildFileStamp() {
        assertEquals("etag-1", WebDavScanner.buildFileStamp("\"etag-1\"", 100L, 200L))
        assertEquals("100:200", WebDavScanner.buildFileStamp(null, 100L, 200L))
        assertEquals("5:0", WebDavScanner.buildFileStamp("\"\"", 5L, 0L))
        assertNull(WebDavScanner.buildFileStamp("", 0L, 0L))

        val scanner = WebDavScanner()
        val root = "http://example.com/dav"
        val sidecar = "$root/RJ000001/dlsite.json"
        val track =
            WebDavFileInfo(
                url = "$root/RJ000001/正篇/01.wav",
                name = "01.wav",
                size = 1L,
                parentDirName = "正篇",
            )
        val deep =
            WebDavFileInfo(
                url = "$root/RJ000001/a/b/c/d/e/05.wav",
                name = "05.wav",
                size = 1L,
                parentDirName = "e",
            )
        val loose =
            WebDavFileInfo(
                url = "$root/other/01.wav",
                name = "01.wav",
                size = 1L,
                parentDirName = "other",
            )
        val results = mutableListOf(track, deep, loose)

        scanner.attachDoujinSidecars(
            scanRootUrl = root,
            doujinByDir =
                mapOf(
                    "$root/RJ000001" to (sidecar to "stamp-1"),
                    root to ("$root/dlsite.json" to "stamp-root"),
                ),
            results = results,
        )

        assertEquals(sidecar, results[0].scannedDoujinUrl)
        assertEquals("stamp-1", results[0].scannedDoujinStamp)
        assertNull(results[1].scannedDoujinUrl)
        assertNull(results[2].scannedDoujinUrl)
    }

    @Test
    fun parseWebDavDateAndDiscSubDirRules() {
        assertEquals(0L, WebDavScanner.parseWebDavDate(null))
        assertEquals(0L, WebDavScanner.parseWebDavDate(""))
        assertEquals(0L, WebDavScanner.parseWebDavDate("not-a-date"))

        val rfc1123 = WebDavScanner.parseWebDavDate("Mon, 12 Jan 2026 08:30:00 GMT")
        assertTrue(rfc1123 > 0L)
        assertEquals(rfc1123, WebDavScanner.parseWebDavDate("2026-01-12T08:30:00Z"))
        assertEquals(rfc1123, WebDavScanner.parseWebDavDate("2026-01-12T08:30:00+00:00"))
        assertEquals(rfc1123 + 123L, WebDavScanner.parseWebDavDate("2026-01-12T08:30:00.123Z"))

        assertTrue(WebDavScanner.isDiscSubDir("CD1"))
        assertTrue(WebDavScanner.isDiscSubDir(" disc 02 "))
        assertTrue(WebDavScanner.isDiscSubDir("Disk3"))
        assertFalse(WebDavScanner.isDiscSubDir("特典"))
        assertFalse(WebDavScanner.isDiscSubDir("CD1 Bonus"))
    }

    private fun mockUriParsing() {
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers
            {
                val raw = firstArg<String>()
                mockk<Uri>(relaxed = true).also { every { it.toString() } returns raw }
            }
    }

    /** 用 JDK StAX 驱动 XmlPullParser 契约，避免依赖 android.jar 的 XmlPullParserFactory 桩实现。 */
    private fun mockXmlParserFactory() {
        val factory = mockk<XmlPullParserFactory>(relaxed = true)
        every { factory.newPullParser() } answers
            {
                val state = XmlState()
                val parser = mockk<XmlPullParser>(relaxed = true)

                fun advance(): Int {
                    val stream =
                        state.reader ?: throw XmlPullParserException("setInput was not called")
                    while (true) {
                        val next =
                            try {
                                stream.next()
                            } catch (e: XMLStreamException) {
                                throw XmlPullParserException(e.message, parser, e)
                            }
                        when (next) {
                            XMLStreamConstants.START_ELEMENT -> {
                                state.event = XmlPullParser.START_TAG
                                state.name = stream.localName
                                state.text = ""
                                return state.event
                            }
                            XMLStreamConstants.END_ELEMENT -> {
                                state.event = XmlPullParser.END_TAG
                                state.name = stream.localName
                                state.text = ""
                                return state.event
                            }
                            XMLStreamConstants.CHARACTERS,
                            XMLStreamConstants.CDATA,
                            XMLStreamConstants.SPACE,
                            -> {
                                state.event = XmlPullParser.TEXT
                                state.name = null
                                state.text = stream.text
                                return state.event
                            }
                            XMLStreamConstants.END_DOCUMENT -> {
                                state.event = XmlPullParser.END_DOCUMENT
                                state.name = null
                                state.text = ""
                                return state.event
                            }
                            else -> continue
                        }
                    }
                }

                fun readText(): String {
                    val sb = StringBuilder()
                    while (true) {
                        when (val event = advance()) {
                            XmlPullParser.TEXT -> sb.append(state.text)
                            XmlPullParser.END_TAG -> return sb.toString()
                            else -> throw XmlPullParserException(
                                "Unexpected event $event in nextText()",
                                parser,
                                null,
                            )
                        }
                    }
                }

                every { parser.setInput(any<InputStream>(), any()) } answers
                    {
                        val inputFactory =
                            XMLInputFactory.newInstance().apply {
                                setProperty(XMLInputFactory.SUPPORT_DTD, false)
                                setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
                            }
                        state.reader =
                            inputFactory.createXMLStreamReader(
                                firstArg<InputStream>(),
                                secondArg<String>(),
                            )
                    }
                every { parser.eventType } answers { state.event }
                every { parser.name } answers { state.name }
                every { parser.next() } answers { advance() }
                every { parser.nextText() } answers { readText() }
                parser
            }
        mockkStatic(XmlPullParserFactory::class)
        every { XmlPullParserFactory.newInstance() } returns factory
    }

    private fun fakeClient(
        requests: MutableList<Request>,
        responseFor: (String) -> Pair<Int, String>,
    ): OkHttpClient {
        val client = mockk<OkHttpClient>()
        every { client.newCall(any()) } answers
            {
                val request = firstArg<Request>()
                requests.add(request)
                val (code, xml) = responseFor(request.url.toString())
                val call = mockk<Call>()
                every { call.execute() } returns
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message(if (code == 207) "Multi-Status" else "Error")
                        .body(xml.toResponseBody("application/xml; charset=utf-8".toMediaType()))
                        .build()
                call
            }
        return client
    }

    private fun scanWith(
        serverUrl: String = "http://example.com/dav/",
        responseFor: (String) -> Pair<Int, String>,
    ): Pair<WebDavScanner.ScanResult, List<Request>> {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val scanner = WebDavScanner(fakeClient(requests, responseFor))
        val result = runBlocking { scanner.scan(serverUrl, "", "") }
        return result to requests.toList()
    }

    private fun probeWith(
        albumUrl: String = "http://example.com/dav/album/",
        responseFor: (String) -> Pair<Int, String>,
    ): Pair<List<ExtraMediaItem>?, List<Request>> {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val scanner = WebDavScanner(fakeClient(requests, responseFor))
        val extras = runBlocking { scanner.probeAlbumExtraMedia(albumUrl, null) }
        return extras to requests.toList()
    }

    private fun multistatus(vararg bodies: String): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<D:multistatus xmlns:D=\"DAV:\">\n" +
            bodies.joinToString("\n") +
            "\n</D:multistatus>"

    private fun entry(
        href: String,
        length: Long? = null,
        etag: String? = null,
        modified: String? = null,
        collection: Boolean = false,
    ): String =
        buildString {
            append("<D:response><D:href>$href</D:href><D:propstat><D:prop>")
            if (collection) append("<D:resourcetype><D:collection/></D:resourcetype>")
            if (length != null) append("<D:getcontentlength>$length</D:getcontentlength>")
            if (modified != null) append("<D:getlastmodified>$modified</D:getlastmodified>")
            if (etag != null) append("<D:getetag>$etag</D:getetag>")
            append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
        }
}

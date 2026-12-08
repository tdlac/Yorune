/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * WebDavLiveUrlResolverTest.kt is part of Auxio.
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

import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebDavLiveUrlResolverTest {

    @Test
    fun resolveUrlFromXml_renameMatch_returnsUpdatedUrl() {
        // 场景 1：改名命中（缓存为简体 三桥渡，服务端为繁体 三橋渡，编号 RJ364241）
        val cachedUrl =
            "http://example.com/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A1%A5%E6%B8%A1/01.mp3"

        val parentXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                            <D:response>
                                <D:href>/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A9%8B%E6%B8%A1/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val albumXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A9%8B%E6%B8%A1/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                            <D:response>
                                <D:href>/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A9%8B%E6%B8%A1/01.mp3</D:href>
                                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val resolved = WebDavLiveUrlResolver.resolveUrlFromXml(cachedUrl, parentXml, albumXml)
        assertEquals(
            "http://example.com/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A9%8B%E6%B8%A1/01.mp3",
            resolved,
        )
    }

    @Test
    fun resolveUrlFromXml_fileNotFound_returnsNull() {
        // 场景 2：文件真不存在
        val cachedUrl =
            "http://example.com/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A1%A5%E6%B8%A1/deleted.mp3"

        val parentXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A9%8B%E6%B8%A1/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val albumXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5Bcocorita%5D%5BRJ364241%5D%20%E4%B8%89%E6%A9%8B%E6%B8%A1/01.mp3</D:href>
                                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val resolved = WebDavLiveUrlResolver.resolveUrlFromXml(cachedUrl, parentXml, albumXml)
        assertNull(resolved)
    }

    @Test
    fun resolveUrlFromXml_withSubdirectory_returnsUpdatedUrl() {
        // 场景 3：路径里有子目录 Disc 1，专辑真实名称从截断变为全名
        val cachedUrl =
            "http://example.com/dav/voice/%5Bpoisonist%5D%5BBJ02206339%5D%20Short/Disc%201/01.mp3"

        val parentXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5Bpoisonist%5D%5BBJ02206339%5D%20Full%20Album%20Name/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val subDirXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5Bpoisonist%5D%5BBJ02206339%5D%20Full%20Album%20Name/Disc%201/01.mp3</D:href>
                                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val resolved = WebDavLiveUrlResolver.resolveUrlFromXml(cachedUrl, parentXml, subDirXml)
        assertEquals(
            "http://example.com/dav/voice/%5Bpoisonist%5D%5BBJ02206339%5D%20Full%20Album%20Name/Disc%201/01.mp3",
            resolved,
        )
    }

    @Test
    fun findAlbumSegment_multipleRjCodes_picksOutermostAlbum() {
        val segments =
            listOf("dav", "voice", "[RJ123456] Main Album", "カウントダウンボイスRJ01119727", "5日前.mp3")
        val match = WebDavLiveUrlResolver.findAlbumSegment(segments)
        org.junit.Assert.assertNotNull(match)
        assertEquals(2, match?.first)
        assertEquals("RJ123456", match?.second)
    }

    @Test
    fun fileNameMatches_nfcAndNfd_matchesSuccessfully() {
        val nfc = Normalizer.normalize("がぎぐげご", Normalizer.Form.NFC)
        val nfd = Normalizer.normalize("がぎぐげご", Normalizer.Form.NFD)
        org.junit.Assert.assertNotEquals(nfc, nfd)
        org.junit.Assert.assertTrue(WebDavLiveUrlResolver.fileNameMatches(nfc, nfd))
    }

    @Test
    fun matchAlbumEntry_and_matchFileEntry_helpersWorkCorrectly() {
        val entries =
            listOf(
                WebDavLiveUrlResolver.PropfindEntry(
                    "/dav/voice/RJ123456_Album/",
                    isCollection = true,
                ),
                WebDavLiveUrlResolver.PropfindEntry(
                    "/dav/voice/RJ123456_Album/track01.mp3",
                    isCollection = false,
                ),
            )
        val albumMatch = WebDavLiveUrlResolver.matchAlbumEntry(entries, "RJ123456")
        org.junit.Assert.assertNotNull(albumMatch)
        assertEquals("/dav/voice/RJ123456_Album/", albumMatch?.href)

        val fileMatch = WebDavLiveUrlResolver.matchFileEntry(entries, "track01.mp3")
        org.junit.Assert.assertNotNull(fileMatch)
        assertEquals("/dav/voice/RJ123456_Album/track01.mp3", fileMatch?.href)
    }

    @Test
    fun unescapeXml_and_parsePropfindXml_ampersandDirectoryMatches() {
        // ① &amp; 目录名匹配成功
        val xml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5BRJ123456%5D%20Rock%20&amp;%20Roll/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()
        val entries = WebDavLiveUrlResolver.parsePropfindXml(xml)
        val match = WebDavLiveUrlResolver.matchAlbumEntry(entries, "RJ123456")
        org.junit.Assert.assertNotNull(match)
        assertEquals("/dav/voice/%5BRJ123456%5D%20Rock%20&%20Roll/", match?.href)
    }

    @Test
    fun unescapeXml_numericEntities_resolvesCorrectly() {
        // ② &#38; 数字实体与十六进制数字实体
        val decResult = WebDavLiveUrlResolver.unescapeXml("Rock &#38; Roll")
        assertEquals("Rock & Roll", decResult)
        val hexResult = WebDavLiveUrlResolver.unescapeXml("Rock &#x26; Roll")
        assertEquals("Rock & Roll", hexResult)
    }

    @Test
    fun unescapeXml_specialCharacters_resolvesCorrectly() {
        // ③ < > "
        val result =
            WebDavLiveUrlResolver.unescapeXml("&lt;Artist&gt; &quot;Song&quot; &apos;Single&apos;")
        assertEquals("<Artist> \"Song\" 'Single'", result)
    }

    @Test
    fun unescapeXml_doubleEscaped_unescapesOnlyOneLevel() {
        // ④ 双重转义 &amp;amp; 只还原一层为 &amp;
        val result = WebDavLiveUrlResolver.unescapeXml("&amp;amp;")
        assertEquals("&amp;", result)
        val resultWithTag = WebDavLiveUrlResolver.unescapeXml("&amp;lt;")
        assertEquals("&lt;", resultWithTag)
    }

    @Test
    fun resolveUrlFromXml_ampersandInAlbumAndFile_matchesCachedUrl() {
        // ⑤ 反转义后 URLDecoder.decode(href) 能对上缓存 URL
        val cachedUrl =
            "http://example.com/dav/voice/%5BRJ999999%5D%20Rock%20%26%20Roll/A%20%26%20B.mp3"

        val parentXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                            <D:response>
                                <D:href>/dav/voice/%5BRJ999999%5D%20Rock%20&amp;%20Roll/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val albumXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5BRJ999999%5D%20Rock%20&amp;%20Roll/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                            <D:response>
                                <D:href>/dav/voice/%5BRJ999999%5D%20Rock%20&amp;%20Roll/A%20&amp;%20B.mp3</D:href>
                                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val resolved = WebDavLiveUrlResolver.resolveUrlFromXml(cachedUrl, parentXml, albumXml)
        org.junit.Assert.assertNotNull(resolved)
        val decodedResolved = java.net.URLDecoder.decode(resolved, "UTF-8")
        val decodedCached = java.net.URLDecoder.decode(cachedUrl, "UTF-8")
        assertEquals(decodedCached, decodedResolved)
    }

    @Test
    fun resolverOkHttpClient_configurationMatchesExpectations() {
        val client = WebDavLiveUrlResolver.resolverOkHttpClient
        val defaultClient = org.oxycblt.auxio.playback.service.WebDavDataSource.defaultOkHttpClient
        assertEquals(3000, client.connectTimeoutMillis)
        assertEquals(5000, client.readTimeoutMillis)
        assertEquals(6000, client.callTimeoutMillis)
        assertEquals(defaultClient.connectionPool, client.connectionPool)
        assertEquals(defaultClient.authenticator, client.authenticator)
    }

    @Test
    fun fileNameScore_looseRulesRankBehindExactAndUnicode() {
        assertEquals(0, WebDavLiveUrlResolver.fileNameScore("01.flac", "01.flac"))
        val nfc = Normalizer.normalize("がぎぐげご", Normalizer.Form.NFC)
        val nfd = Normalizer.normalize("がぎぐげご", Normalizer.Form.NFD)
        assertEquals(1, WebDavLiveUrlResolver.fileNameScore(nfc, nfd))
        // 网盘冲突尾缀：带空格、不带空格、连套两层
        assertEquals(2, WebDavLiveUrlResolver.fileNameScore("01 (1).flac", "01.flac"))
        assertEquals(2, WebDavLiveUrlResolver.fileNameScore("01(2).flac", "01.flac"))
        assertEquals(2, WebDavLiveUrlResolver.fileNameScore("01 (1) (3).flac", "01.flac"))
        // 重新封装：同基名换容器，比尾缀更远一档
        assertEquals(3, WebDavLiveUrlResolver.fileNameScore("01.mp3", "01.flac"))
        assertEquals(3, WebDavLiveUrlResolver.fileNameScore("01 (1).MP3", "01.flac"))
        assertNull(WebDavLiveUrlResolver.fileNameScore("02.flac", "01.flac"))
    }

    @Test
    fun fileNameScore_rejectsNamesThatOnlyLookLikeConflictSuffix() {
        // 括号里不是纯数字的（伴奏、重制年份）是另一首歌，不是冲突副本
        assertNull(WebDavLiveUrlResolver.fileNameScore("01 (inst).flac", "01.flac"))
        assertNull(WebDavLiveUrlResolver.fileNameScore("01 (2024 Remaster).flac", "01.flac"))
        // 尾缀反过来套在目标上也成立，但只认整段落在末尾的数字括号
        assertNull(WebDavLiveUrlResolver.fileNameScore("01 (1) extra.flac", "01.flac"))
    }

    @Test
    fun fileNameScore_repackagedNeedsAnExtensionOnBothSides() {
        // 一边没扩展名时「换容器」无从判断，不能把 01 当成 01.flac 的重新封装
        assertNull(WebDavLiveUrlResolver.fileNameScore("01", "01.flac"))
        assertNull(WebDavLiveUrlResolver.fileNameScore("01.flac", "01"))
        // 同名只差大小写扩展名，算冲突档：内容对不上时不比换容器更可疑
        assertEquals(2, WebDavLiveUrlResolver.fileNameScore("01.FLAC", "01.flac"))
    }

    @Test
    fun matchFileEntry_exactMatchWinsOverLooserCandidatesListedFirst() {
        val entries =
            listOf(
                WebDavLiveUrlResolver.PropfindEntry(
                    "/dav/x/[RJ700000] a/01 (1).flac",
                    isCollection = false,
                ),
                WebDavLiveUrlResolver.PropfindEntry(
                    "/dav/x/[RJ700000] a/01.mp3",
                    isCollection = false,
                ),
                WebDavLiveUrlResolver.PropfindEntry(
                    "/dav/x/[RJ700000] a/01.flac",
                    isCollection = false,
                ),
                WebDavLiveUrlResolver.PropfindEntry("/dav/x/[RJ700000] a/", isCollection = true),
            )
        assertEquals(
            "/dav/x/[RJ700000] a/01.flac",
            WebDavLiveUrlResolver.matchFileEntry(entries, "01.flac")?.href,
        )
    }

    @Test
    fun matchFileEntry_conflictSuffixWinsOverRepackaged() {
        val entries =
            listOf(
                WebDavLiveUrlResolver.PropfindEntry(
                    "/dav/x/[RJ700000] a/01.mp3",
                    isCollection = false,
                ),
                WebDavLiveUrlResolver.PropfindEntry(
                    "/dav/x/[RJ700000] a/01 (1).flac",
                    isCollection = false,
                ),
            )
        assertEquals(
            "/dav/x/[RJ700000] a/01 (1).flac",
            WebDavLiveUrlResolver.matchFileEntry(entries, "01.flac")?.href,
        )
    }

    @Test
    fun resolveUrlFromXml_repackagedExtension_returnsNewContainerUrl() {
        // 云上整张专辑重新封装：flac 换成 mp3，歌词该跟着挪到新网址名下
        val cachedUrl = "http://example.com/dav/voice/%5BRJ700001%5D%20Album/01.flac"

        val parentXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5BRJ700001%5D%20Album/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val albumXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5BRJ700001%5D%20Album/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                            <D:response>
                                <D:href>/dav/voice/%5BRJ700001%5D%20Album/01.mp3</D:href>
                                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        assertEquals(
            "http://example.com/dav/voice/%5BRJ700001%5D%20Album/01.mp3",
            WebDavLiveUrlResolver.resolveUrlFromXml(cachedUrl, parentXml, albumXml),
        )
    }

    @Test
    fun resolveUrlFromXml_conflictSuffixName_returnsRenamedFileUrl() {
        // 同步客户端不覆盖、改加尾缀：缓存里的 01 曲名.flac 已经没了，云上只剩 01 曲名 (1).flac
        val cachedUrl =
            "http://example.com/dav/voice/%5BRJ700002%5D%20Voice/01%20%E6%9B%B2%E5%90%8D.flac"

        val parentXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5BRJ700002%5D%20Voice/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val albumXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                            <D:response>
                                <D:href>/dav/voice/%5BRJ700002%5D%20Voice/</D:href>
                                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
                            </D:response>
                            <D:response>
                                <D:href>/dav/voice/%5BRJ700002%5D%20Voice/01%20%E6%9B%B2%E5%90%8D%20(1).flac</D:href>
                                <D:propstat><D:prop><D:resourcetype/></D:prop></D:propstat>
                            </D:response>
                        </D:multistatus>
            """
                .trimIndent()

        val resolved = WebDavLiveUrlResolver.resolveUrlFromXml(cachedUrl, parentXml, albumXml)
        org.junit.Assert.assertNotNull(resolved)
        // 括号在网址里可能被编码，也可能原样保留，只比解码后的那一条
        assertEquals(
            java.net.URLDecoder.decode(
                "http://example.com/dav/voice/%5BRJ700002%5D%20Voice/01%20%E6%9B%B2%E5%90%8D%20(1).flac",
                "UTF-8",
            ),
            java.net.URLDecoder.decode(resolved!!, "UTF-8"),
        )
    }
}

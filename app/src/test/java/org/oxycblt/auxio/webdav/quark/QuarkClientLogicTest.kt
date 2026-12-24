/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * QuarkClientLogicTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.quark

import android.net.Uri
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavScanner

/** 纯 JVM 单测：夸克下载请求头、Cookie/虚拟 URL 缓存、HTTP 异常降级与扫描分类逻辑。 */
class QuarkClientLogicTest {
    private var previousInstance: QuarkClient? = null

    @Before
    fun setUp() {
        previousInstance = QuarkClient.instance
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val raw = firstArg<String>()
            mockk<Uri> { every { this@mockk.toString() } returns raw }
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
        QuarkClient.instance = previousInstance
    }

    private fun newClient(
        cookie: String = "__pus=pus_1; __puus=puus_1",
        registerAsGlobal: Boolean = false,
    ): QuarkClient {
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.quarkCookie } returns cookie
        return QuarkClient(settings, dirCacheFile = null, registerAsGlobal = registerAsGlobal)
    }

    private fun futureExpiry() = System.currentTimeMillis() + 10L * 60L * 1000L

    @Suppress("UNCHECKED_CAST")
    private fun downloadUrlCacheOf(client: QuarkClient): ConcurrentHashMap<String, Any> =
        QuarkClient::class.java
            .getDeclaredField("downloadUrlCache")
            .apply { isAccessible = true }
            .get(client) as ConcurrentHashMap<String, Any>

    private fun putCachedDownloadUrl(
        client: QuarkClient,
        fid: String,
        url: String,
        expiresAtMs: Long,
    ) {
        val cachedUrlClass = Class.forName("org.oxycblt.auxio.webdav.quark.QuarkClient\$CachedUrl")
        val ctor =
            cachedUrlClass.getDeclaredConstructor(String::class.java, java.lang.Long.TYPE)
        ctor.isAccessible = true
        downloadUrlCacheOf(client)[fid] = ctor.newInstance(url, expiresAtMs)
    }

    private fun makeResponse(code: Int, body: String = ""): Response =
        Response.Builder()
            .request(Request.Builder().url("https://drive-pc.quark.cn/1/clouddrive/file/sort").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody())
            .build()

    private fun installMockHttpClient(client: QuarkClient, vararg responses: Response) {
        var index = 0
        val call = mockk<Call>()
        every { call.execute() } answers {
            val current = index.coerceAtMost(responses.lastIndex)
            index++
            responses[current]
        }
        val http = mockk<OkHttpClient>()
        every { http.newCall(any()) } returns call
        QuarkClient::class.java
            .getDeclaredField("httpClient")
            .apply { isAccessible = true }
            .set(client, http)
    }

    private fun item(
        fid: String,
        name: String,
        isFolder: Boolean = false,
        size: Long = 100L,
        modifiedMs: Long = 1700000000000L,
        parentFid: String = "root-id",
    ) = QuarkItem(fid, parentFid, name, isFolder, size, modifiedMs)

    private fun stubScannerClient(entriesByFolder: Map<String, List<QuarkItem>>): QuarkClient {
        val client = mockk<QuarkClient>(relaxed = true)
        coEvery { client.resolvePathToFolderId(any(), any(), any()) } returns "root-id"
        coEvery { client.listAllEntries(any(), any(), any()) } answers {
            entriesByFolder[firstArg<String>()].orEmpty()
        }
        return client
    }

    @Test
    fun buildDownloadHeaders_normalizesCredentialedCookieAndHonorsOverride() {
        val client =
            newClient("Cookie: __guid=g1;\r\n __puus=puus_1; __puus=puus_2; __pus=pus_1")

        val headers = client.buildDownloadHeaders()
        assertEquals(QuarkClient.QUARK_PC_USER_AGENT, headers["User-Agent"])
        assertEquals(QuarkClient.QUARK_REFERER, headers["Referer"])
        assertEquals("__guid=g1; __puus=puus_2; __pus=pus_1", headers["Cookie"])
        assertEquals(3, headers.size)

        val override = client.buildDownloadHeaders("cookie: __pus=override_token")
        assertEquals("__pus=override_token", override["Cookie"])

        QuarkClient.instance = client
        assertEquals(headers, QuarkClient.currentDownloadHeaders())
    }

    @Test
    fun buildDownloadHeaders_omitsCookieWhenBlankAndPreservesFallbackRawCookie() {
        val client = newClient("__guid=g1; foo=bar")

        val fallback = client.buildDownloadHeaders()
        assertEquals(3, fallback.size)
        assertEquals("__guid=g1; foo=bar", fallback["Cookie"])

        val blank = client.buildDownloadHeaders("   ")
        assertEquals(2, blank.size)
        assertFalse(blank.containsKey("Cookie"))

        assertEquals("__pus=only_pus", client.buildDownloadHeaders("  __pus=only_pus  ")["Cookie"])
    }

    @Test
    fun normalizeCookie_deduplicatesKeysAndHandlesMalformedSegments() {
        assertNull(QuarkClient.normalizeCookie("a=1; __puus=; __pus="))
        assertEquals(
            "__guid=1; __puus=latest==; __pus=tok",
            QuarkClient.normalizeCookie(
                "COOKIE: no_equals; =orphan; empty= ; __guid=1; __puus=old; __pus=tok;\r\n __puus=latest=="
            ),
        )
    }

    @Test
    fun mergeCookieHeader_skipsInvalidSetCookiesAndKeepsEqualsInValues() {
        val existing = "__guid=g1; __pus=pus1; __puus=old"
        assertNull(
            QuarkClient.mergeCookieHeader(
                existing,
                listOf("HttpOnly; Path=/", "__puus=; Path=/", "__pus=pus1; Path=/"),
            )
        )
        assertEquals(
            "__guid=g1; __pus=pus1; __puus=new==; ctoken=ct_1",
            QuarkClient.mergeCookieHeader(
                existing,
                listOf(
                    "HttpOnly; Path=/",
                    "__puus=; Path=/",
                    "__puus=new==; Path=/; Domain=.quark.cn; HttpOnly",
                    "ctoken=ct_1; Path=/",
                ),
            ),
        )
    }

    @Test
    fun invalidateVirtualUrl_clearsOnlyMatchingFidInGlobalInstance() {
        val client = newClient(registerAsGlobal = true)
        val url = QuarkUrl.buildFileUrl("fid-1", "工作/01.flac")
        val otherUrl = QuarkUrl.buildFileUrl("fid-2", "工作/02.flac")
        putCachedDownloadUrl(client, "fid-1", "https://cdn.example.com/d1", futureExpiry())
        putCachedDownloadUrl(client, "fid-2", "https://cdn.example.com/d2", futureExpiry())

        assertEquals("https://cdn.example.com/d1", QuarkClient.resolveUrlBlocking(url))
        assertEquals("https://cdn.example.com/d2", QuarkClient.resolveUrlBlocking(otherUrl))

        QuarkClient.invalidateVirtualUrl("https://alist.example.com/dav/01.flac")
        QuarkClient.invalidateVirtualUrl("")
        QuarkClient.invalidateVirtualUrl("https://quarkdrive.internal/f/")
        assertTrue(downloadUrlCacheOf(client).containsKey("fid-1"))

        QuarkClient.invalidateVirtualUrl(url)
        assertFalse(downloadUrlCacheOf(client).containsKey("fid-1"))
        assertTrue(downloadUrlCacheOf(client).containsKey("fid-2"))
        assertNull(QuarkClient.resolveUrlBlocking(url))

        QuarkClient.instance = null
        QuarkClient.invalidateVirtualUrl(otherUrl)
    }

    @Test
    fun downloadUrlCache_clearDirectoryCachesAndInvalidateDownloadUrl() {
        val client = newClient()
        putCachedDownloadUrl(client, "fid-a", "https://cdn.example.com/a", futureExpiry())
        putCachedDownloadUrl(client, "fid-b", "https://cdn.example.com/b", futureExpiry())
        client.rememberFolderPath("/Music", "dir-1")
        assertEquals("dir-1", client.getCachedFolderId("/Music"))

        client.invalidateDownloadUrl("fid-a")
        assertFalse(downloadUrlCacheOf(client).containsKey("fid-a"))
        assertTrue(downloadUrlCacheOf(client).containsKey("fid-b"))

        client.clearDirectoryCaches()
        assertTrue(downloadUrlCacheOf(client).isEmpty())
        assertNull(client.getCachedFolderId("/Music"))
    }

    @Test
    fun folderPathCache_rememberLookupAndInvalidateCaseInsensitively() {
        val client = newClient()
        assertEquals(QuarkClient.ROOT_FID, client.getCachedFolderId("/"))
        assertEquals(QuarkClient.ROOT_FID, client.getCachedFolderId("  /  "))

        client.rememberFolderPath("/Music/Album", "  dir-42  ")
        client.rememberFolderPath("/Blank", "   ")
        assertEquals("dir-42", client.getCachedFolderId("/Music/Album"))
        assertEquals("dir-42", client.getCachedFolderId("/music\\album/"))
        assertNull(client.getCachedFolderId("/Blank"))

        client.invalidateFolderPath("/MUSIC/ALBUM")
        assertNull(client.getCachedFolderId("/Music/Album"))
    }

    @Test
    fun httpAuthFailure_listAllEntriesAndFetchAccountInfoThrowAuthRequired() {
        val client401 = newClient()
        installMockHttpClient(client401, makeResponse(401))
        val listError =
            assertThrows(QuarkAuthRequiredException::class.java) {
                runBlocking { client401.listAllEntries("0", forceRefresh = true) }
            }
        assertTrue(listError.message!!.contains("401"))

        val client403 = newClient()
        installMockHttpClient(client403, makeResponse(403))
        assertThrows(QuarkAuthRequiredException::class.java) {
            runBlocking { client403.fetchAccountInfo() }
        }
    }

    @Test
    fun httpServerErrorOrEmptyBody_listAllEntriesDegradesSafely() {
        val client = newClient()
        installMockHttpClient(client, makeResponse(500), makeResponse(200), makeResponse(500))

        val serverError =
            assertThrows(IOException::class.java) {
                runBlocking { client.listAllEntries("0", forceRefresh = true) }
            }
        assertTrue(serverError.message!!.contains("HTTP 500"))

        assertTrue(runBlocking { client.listAllEntries("0", forceRefresh = true) }.isEmpty())

        assertThrows(IOException::class.java) {
            runBlocking { client.resolvePathToFolderId("/Sub", forceRefresh = true) }
        }
    }

    @Test
    fun scanner_classifiesAudioExtensionsAndIgnoresNonMediaFiles() = runBlocking {
        val entries =
            listOf(
                item("a1", "01.FLAC"),
                item("a2", "02.mp3"),
                item("a3", "03.m4a"),
                item("a4", "04.aac"),
                item("a5", "05.ogg"),
                item("a6", "06.opus"),
                item("a7", "07.wav"),
                item("a8", "08.wma"),
                item("a9", "09.ape"),
                item("a10", "10.alac"),
                item("z1", "bonus.ZIP", size = 4096L),
                item("h1", ".DS_Store", size = 10L),
                item("t1", "temp.crdownload", size = 10L),
                item("u1", "readme.md", size = 10L),
            )
        val client = stubScannerClient(mapOf("root-id" to entries))

        val result = QuarkScanner(client).scan("/")
        val byName = result.files.associateBy { it.name }

        assertFalse(result.truncated)
        assertEquals(11, result.files.size)
        assertEquals(10, result.files.count { !it.name.endsWith(".ZIP", ignoreCase = true) })
        assertEquals(QuarkUrl.buildFileUrl("a1", "01.FLAC"), byName["01.FLAC"]?.url)
        assertEquals("/01.FLAC", byName["01.FLAC"]?.path)
        assertEquals("a1:100:1700000000000", byName["01.FLAC"]?.etag)
        assertEquals("/bonus.ZIP", byName["bonus.ZIP"]?.path)
        assertFalse(byName.containsKey(".DS_Store"))
        assertFalse(byName.containsKey("temp.crdownload"))
        assertFalse(byName.containsKey("readme.md"))
    }

    @Test
    fun scanner_selectsCoverByPriorityAndCollectsExtras() = runBlocking {
        val coverUrl = QuarkUrl.buildFileUrl("img-cover", "RJ123456 作品/COVER.PNG")
        val dlsiteUrl = QuarkUrl.buildFileUrl("dj-1", "RJ123456 作品/dlsite.json")
        val entriesByFolder =
            mapOf(
                "root-id" to
                    listOf(
                        item("album", "RJ123456 作品", isFolder = true, size = 0L),
                    ),
                "album" to
                    listOf(
                        item("aud-1", "01.flac", parentFid = "album"),
                        item("img-scan", "scan01.png", size = 40L, parentFid = "album"),
                        item("img-folder", "folder.jpg", size = 41L, parentFid = "album"),
                        item("img-cover", "COVER.PNG", size = 42L, parentFid = "album"),
                        item("img-front", "front.jpeg", size = 43L, parentFid = "album"),
                        item("pdf-1", "Booklet.pdf", size = 20L, parentFid = "album"),
                        item("txt-1", "readme.txt", size = 10L, parentFid = "album"),
                        item("vid-1", "PV.MP4", size = 30L, parentFid = "album"),
                        item("dj-1", "dlsite.json", size = 50L, parentFid = "album"),
                        item("disc-1", "Disc 1", isFolder = true, size = 0L, parentFid = "album"),
                    ),
                "disc-1" to
                    listOf(
                        item("aud-2", "02.flac", parentFid = "disc-1"),
                    ),
            )
        val client = stubScannerClient(entriesByFolder)

        val result = QuarkScanner(client).scan("/")
        val byName = result.files.associateBy { it.name }

        assertEquals(2, result.files.size)
        for (audio in result.files) {
            assertEquals(coverUrl, audio.coverUrl)
            assertEquals("img-cover:42:1700000000000", audio.coverStamp)
            assertEquals(dlsiteUrl, audio.scannedDoujinUrl)
            assertEquals("dj-1:50:1700000000000", audio.scannedDoujinStamp)
        }
        assertEquals("aud-1:100:1700000000000", byName["01.flac"]?.etag)

        val extras = byName["01.flac"]!!.extraMedia
        assertEquals(4, extras.size)
        val extrasByUri = extras.associateBy { it.uri.toString() }
        assertEquals(
            ExtraMediaItem.MediaType.PDF,
            extrasByUri[QuarkUrl.buildFileUrl("pdf-1", "RJ123456 作品/Booklet.pdf")]?.type,
        )
        assertEquals(
            ExtraMediaItem.MediaType.TXT,
            extrasByUri[QuarkUrl.buildFileUrl("txt-1", "RJ123456 作品/readme.txt")]?.type,
        )
        assertEquals(
            ExtraMediaItem.MediaType.VIDEO,
            extrasByUri[QuarkUrl.buildFileUrl("vid-1", "RJ123456 作品/PV.MP4")]?.type,
        )
        assertEquals(
            ExtraMediaItem.MediaType.IMAGE,
            extrasByUri[QuarkUrl.buildFileUrl("img-scan", "RJ123456 作品/scan01.png")]?.type,
        )
        assertTrue(byName["02.flac"]!!.extraMedia.isEmpty())
        verify { client.rememberFolderPath("/RJ123456 作品/Disc 1", "disc-1") }
        verify { client.flushDirectoryCache() }
    }

    @Test
    fun scanner_mergesOrphanExtrasAndSkipsZipInheritance() = runBlocking {
        val entriesByFolder =
            mapOf(
                "root-id" to
                    listOf(
                        item("album", "RJ654321 专辑", isFolder = true, size = 0L),
                        item("sync", "同步盘", isFolder = true, size = 0L),
                    ),
                "album" to
                    listOf(
                        item("aud-1", "01.flac", parentFid = "album"),
                        item("cover", "cover.jpg", size = 40L, parentFid = "album"),
                        item("extras", "特典", isFolder = true, size = 0L, parentFid = "album"),
                    ),
                "extras" to
                    listOf(
                        item("bonus", "bonus.png", size = 50L, parentFid = "extras"),
                        item("script", "script.txt", size = 12L, parentFid = "extras"),
                    ),
                "sync" to
                    listOf(
                        item("zip-1", "pack.zip", size = 4096L, parentFid = "sync"),
                        item("aud-2", "sibling.flac", parentFid = "sync"),
                        item("art", "art.png", size = 60L, parentFid = "sync"),
                        item("guide", "guide.txt", size = 14L, parentFid = "sync"),
                    ),
            )
        val client = stubScannerClient(entriesByFolder)

        val result = QuarkScanner(client).scan("/")
        val byName = result.files.associateBy { it.name }

        assertEquals(3, result.files.size)
        val albumExtras = byName["01.flac"]!!.extraMedia
        assertEquals(2, albumExtras.size)
        assertEquals(setOf("bonus.png", "script.txt"), albumExtras.map { it.name }.toSet())
        assertEquals(setOf("特典"), albumExtras.map { it.parentDirName }.toSet())
        assertTrue(byName["pack.zip"]!!.extraMedia.isEmpty())
        assertEquals(listOf("guide.txt"), byName["sibling.flac"]!!.extraMedia.map { it.name })
    }

    @Test
    fun scanner_emptyRootDirectoryCompletesWithoutFiles() = runBlocking {
        val client = stubScannerClient(mapOf("root-id" to emptyList()))
        var progressCalls = 0
        var lastScanned = 0
        var lastFound = -1

        val result =
            QuarkScanner(client).scan("/") { scanned, found ->
                progressCalls++
                lastScanned = scanned
                lastFound = found
            }

        assertTrue(result.files.isEmpty())
        assertFalse(result.truncated)
        assertEquals(1, progressCalls)
        assertEquals(1, lastScanned)
        assertEquals(0, lastFound)
        verify { client.clearDirectoryCaches() }
        coVerify { client.resolvePathToFolderId("/", true, null) }
        verify { client.rememberFolderPath("/", "root-id") }
        verify { client.flushDirectoryCache() }
    }

    @Test
    fun scanner_listFailureRetriesThenDegradesAndAuthFailureAborts() = runBlocking {
        val client = mockk<QuarkClient>(relaxed = true)
        coEvery { client.resolvePathToFolderId(any(), any(), any()) } returns "root-id"
        coEvery { client.listAllEntries(any(), any(), any()) } throws IOException("transient")

        val degraded = QuarkScanner(client).scan("/")
        assertTrue(degraded.files.isEmpty())
        assertFalse(degraded.truncated)
        coVerify(exactly = 3) { client.listAllEntries(any(), any(), any()) }

        val authClient = mockk<QuarkClient>(relaxed = true)
        coEvery { authClient.resolvePathToFolderId(any(), any(), any()) } returns "root-id"
        coEvery { authClient.listAllEntries(any(), any(), any()) } throws
            QuarkAuthRequiredException("expired")
        assertThrows(QuarkAuthRequiredException::class.java) {
            runBlocking { QuarkScanner(authClient).scan("/") }
        }
        coVerify(exactly = 1) { authClient.listAllEntries(any(), any(), any()) }
    }
}

/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139ClientLogicTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import android.net.Uri
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.detail.extra.ExtraMediaItem
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavScanner

class Cloud139ClientLogicTest {
    private var previousInstance: Cloud139Client? = null

    @Before
    fun setUp() {
        previousInstance = Cloud139Client.instance
        mockkStatic(Uri::class)
        every { Uri.parse(any()) } answers {
            val raw = firstArg<String>()
            mockk<Uri> { every { this@mockk.toString() } returns raw }
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(Uri::class)
        Cloud139Client.instance = previousInstance
    }

    private fun newClient(
        authorized: Boolean = true,
        writer: Cloud139PersonalNewWriter = mockk(relaxed = true),
    ): Pair<Cloud139Client, Cloud139PersonalNewWriter> {
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.hasCloud139WriteCredential } returns authorized
        every { settings.isCloud139Authorized } returns authorized
        return Cloud139Client(settings, writer, null) to writer
    }

    private fun futureExpiry() = System.currentTimeMillis() + 600_000L

    @Test
    fun `buildFileUrl round-trips Chinese and special characters in id and relative path`() {
        val fileId = "fid-中文-&?#"
        val relPath = "同人音声/RJ123456 [特典]/01 主题曲.flac"

        val url = Cloud139Url.buildFileUrl(fileId, relPath)

        assertTrue(url.startsWith("https://${Cloud139Url.VIRTUAL_HOST}/f/"))
        assertFalse(url.contains(" "))
        assertEquals(fileId, Cloud139Url.extractFileId(url))
        assertEquals("/$relPath", Cloud139Url.extractRelativePath(url))
    }

    @Test
    fun `buildDirUrl round-trips nested Chinese directory paths`() {
        val bare = Cloud139Url.buildDirUrl("dir-9", "")
        assertEquals("https://${Cloud139Url.VIRTUAL_HOST}/d/dir-9/", bare)
        assertEquals("dir-9", Cloud139Url.extractFileId(bare))
        assertEquals("/", Cloud139Url.extractRelativePath(bare))

        val nested = Cloud139Url.buildDirUrl("dir-9", "同步盘/作品A/Disc 1")
        assertEquals("dir-9", Cloud139Url.extractFileId(nested))
        assertEquals("/同步盘/作品A/Disc 1", Cloud139Url.extractRelativePath(nested))
    }

    @Test
    fun `isCloud139Url accepts case-insensitive virtual host and rejects lookalikes`() {
        assertTrue(Cloud139Url.isCloud139Url("HTTPS://CMCLOUD139.INTERNAL/f/id1/a.mp3"))
        assertTrue(Cloud139Url.isCloud139Url("http://cmcloud139.internal/d/dir1/"))
        assertFalse(Cloud139Url.isCloud139Url(null))
        assertFalse(Cloud139Url.isCloud139Url("   "))
        assertFalse(Cloud139Url.isCloud139Url("https://cmcloud139.internal"))
        assertFalse(Cloud139Url.isCloud139Url("https://cmcloud139.internal.evil.com/f/id1/a.mp3"))
        assertFalse(Cloud139Url.isCloud139Url("https://alist.example.com/dav/a.mp3"))
    }

    @Test
    fun `extractFileId and extractRelativePath validate and decode virtual urls`() {
        assertNull(Cloud139Url.extractFileId("https://cmcloud139.internal/x/id1/a.mp3"))
        assertNull(Cloud139Url.extractFileId("https://cmcloud139.internal/f/"))
        assertNull(Cloud139Url.extractFileId("https://cmcloud139.internal/f/%20/a.mp3"))
        assertNull(Cloud139Url.extractFileId("https://alist.example.com/dav/a.mp3"))
        assertEquals("id1", Cloud139Url.extractFileId("https://cmcloud139.internal/f/id1/a.mp3"))

        assertEquals(
            "/",
            Cloud139Url.extractRelativePath("https://cmcloud139.internal/f/id1"),
        )
        assertEquals(
            "/01.mp3",
            Cloud139Url.extractRelativePath("https://cmcloud139.internal/f/id1/01.mp3"),
        )
        assertEquals("/", Cloud139Url.extractRelativePath("https://alist.example.com/dav/a.mp3"))
        val url =
            "https://cmcloud139.internal/f/id1/%E5%90%8C%E6%AD%A5%E7%9B%98/CD%201/01%20%E6%9B%B2.flac"
        assertEquals("/同步盘/CD 1/01 曲.flac", Cloud139Url.extractRelativePath(url))
    }

    @Test
    fun `normalizeCloudPath collapses slashes and trims whitespace`() {
        assertEquals("/", Cloud139Client.normalizeCloudPath(""))
        assertEquals("/", Cloud139Client.normalizeCloudPath("///"))
        assertEquals("/", Cloud139Client.normalizeCloudPath("  /  "))
        assertEquals("/同步盘/作品A", Cloud139Client.normalizeCloudPath("  /同步盘//作品A/  "))
    }

    @Test
    fun `invalidateVirtualUrl removes cached direct url and triggers refetch`() = runBlocking {
        val (client, writer) = newClient()
        var calls = 0
        coEvery { writer.getDownloadUrl("file-1") } answers {
            calls++
            "https://cdn.example.com/v$calls" to futureExpiry()
        }
        val virtualUrl = Cloud139Url.buildFileUrl("file-1", "作品/01.flac")

        assertEquals("https://cdn.example.com/v1", client.resolveVirtualUrl(virtualUrl))
        assertTrue(client.isDownloadUrlCached("file-1"))

        Cloud139Client.invalidateVirtualUrl(virtualUrl)

        assertFalse(client.isDownloadUrlCached("file-1"))
        assertEquals("https://cdn.example.com/v2", client.resolveVirtualUrl(virtualUrl))
        assertEquals(2, calls)
    }

    @Test
    fun `invalidateVirtualUrl ignores non cloud139 and malformed urls`() = runBlocking {
        val (client, writer) = newClient()
        coEvery { writer.getDownloadUrl("keep-id") } returns
            ("https://cdn.example.com/keep" to futureExpiry())
        val url = Cloud139Url.buildFileUrl("keep-id", "01.flac")
        assertEquals("https://cdn.example.com/keep", client.resolveVirtualUrl(url))

        Cloud139Client.invalidateVirtualUrl("https://alist.example.com/dav/01.flac")
        Cloud139Client.invalidateVirtualUrl("")
        Cloud139Client.invalidateVirtualUrl("https://cmcloud139.internal/f/")

        assertTrue(client.isDownloadUrlCached("keep-id"))
        assertEquals("https://cdn.example.com/keep", client.getDownloadUrl("keep-id"))
        coVerify(exactly = 1) { writer.getDownloadUrl("keep-id") }
    }

    @Test
    fun `isDownloadUrlCached enforces strict five minute refresh margin boundary`() = runBlocking {
        val (client, writer) = newClient()
        val expiry = System.currentTimeMillis() + 600_000L
        coEvery { writer.getDownloadUrl("ttl-id") } returns
            ("https://cdn.example.com/ttl" to expiry)
        assertEquals("https://cdn.example.com/ttl", client.getDownloadUrl("ttl-id"))

        val margin = 5L * 60L * 1000L
        assertTrue(client.isDownloadUrlCached("ttl-id", expiry - margin - 1L))
        assertFalse(client.isDownloadUrlCached("ttl-id", expiry - margin))
        assertFalse(client.isDownloadUrlCached("ttl-id", expiry))
        assertFalse(client.isDownloadUrlCached("unknown-id"))
    }

    @Test
    fun `getDownloadUrl reuses cache unless forceRefresh or explicit invalidation`() = runBlocking {
        val (client, writer) = newClient()
        var calls = 0
        coEvery { writer.getDownloadUrl("refresh-id") } answers {
            calls++
            "https://cdn.example.com/v$calls" to futureExpiry()
        }

        assertEquals("https://cdn.example.com/v1", client.getDownloadUrl("refresh-id"))
        assertEquals("https://cdn.example.com/v1", client.getDownloadUrl("refresh-id"))
        assertEquals(
            "https://cdn.example.com/v2",
            client.getDownloadUrl("refresh-id", forceRefresh = true),
        )
        client.invalidateDownloadUrl("refresh-id")
        assertEquals("https://cdn.example.com/v3", client.getDownloadUrl("refresh-id"))
        assertEquals(3, calls)
    }

    @Test
    fun `resolveVirtualUrl extracts fileId and rejects invalid virtual address`() = runBlocking {
        val (client, writer) = newClient()
        coEvery { writer.getDownloadUrl("id-77") } returns
            ("https://cdn.example.com/77" to futureExpiry())

        val url = "https://cmcloud139.internal/f/id-77/%E5%B7%A5%E4%BD%9C/01.mp3"
        assertEquals("https://cdn.example.com/77", client.resolveVirtualUrl(url))
        val failure = runCatching { client.resolveVirtualUrl("https://alist.example.com/dav/01.mp3") }
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull() is IOException)
        coVerify(exactly = 1) { writer.getDownloadUrl("id-77") }
    }

    @Test
    fun `selectUncachedFileIds honors nowMs TTL boundary and non-positive maxCount`() = runBlocking {
        val (client, writer) = newClient()
        val expiry = System.currentTimeMillis() + 600_000L
        coEvery { writer.getDownloadUrl("cached-id") } returns
            ("https://cdn.example.com/c" to expiry)
        client.getDownloadUrl("cached-id")

        val cachedUrl = Cloud139Url.buildFileUrl("cached-id", "a.flac")
        val otherUrl = Cloud139Url.buildFileUrl("other-id", "b.flac")
        val margin = 5L * 60L * 1000L

        assertEquals(
            listOf("other-id"),
            client.selectUncachedFileIds(listOf(cachedUrl, otherUrl), nowMs = expiry - margin - 1L),
        )
        assertEquals(
            listOf("cached-id", "other-id"),
            client.selectUncachedFileIds(listOf(cachedUrl, otherUrl), nowMs = expiry - margin),
        )
        assertTrue(client.selectUncachedFileIds(listOf(cachedUrl), maxCount = 0).isEmpty())
    }

    @Test
    fun `prefetchVirtualUrls returns zero without network when unauthorized`() = runBlocking {
        val (client, writer) = newClient(authorized = false)
        val urls = listOf(Cloud139Url.buildFileUrl("id-1", "a.flac"))

        assertEquals(0, client.prefetchVirtualUrls(urls))
        coVerify(exactly = 0) { writer.getDownloadUrl(any()) }
    }

    @Test
    fun `companion helpers are safe when no client instance exists`() = runBlocking {
        Cloud139Client.instance = null
        val url = "https://cmcloud139.internal/f/id-1/a.flac"

        assertNull(Cloud139Client.resolveUrlSuspend(url))
        assertNull(Cloud139Client.resolveUrlBlocking(url))
        assertEquals(0, Cloud139Client.prefetchUrlsSuspend(listOf(url)))
        Cloud139Client.invalidateVirtualUrl(url)
    }

    @Test
    fun `parseIsoTimestampMs handles epoch seconds millis and ISO variants`() {
        assertEquals(0L, Cloud139Client.parseIsoTimestampMs(null))
        assertEquals(0L, Cloud139Client.parseIsoTimestampMs("  "))
        assertEquals(0L, Cloud139Client.parseIsoTimestampMs("not-a-date"))
        assertEquals(1_700_000_000_000L, Cloud139Client.parseIsoTimestampMs("1700000000"))
        assertEquals(1_700_000_000_000L, Cloud139Client.parseIsoTimestampMs("1700000000000"))
        assertEquals(1_704_164_645_000L, Cloud139Client.parseIsoTimestampMs("2024-01-02T03:04:05Z"))
        assertEquals(
            1_704_164_645_000L,
            Cloud139Client.parseIsoTimestampMs("2024-01-02 03:04:05"),
        )
        assertEquals(
            1_704_135_845_123L,
            Cloud139Client.parseIsoTimestampMs("2024-01-02T03:04:05.123+08:00"),
        )
    }

    @Test
    fun `scan classifies Chinese multi-level audio inherits covers and attaches dlsite sidecar`() =
        runBlocking {
            val client = mockk<Cloud139Client>(relaxed = true)
            val coverUrl = Cloud139Url.buildFileUrl("cov-1", "作品A/Cover.JPG")
            val dlsiteUrl = Cloud139Url.buildFileUrl("dj-1", "作品A/dlsite.json")
            val entriesByFolder =
                mapOf(
                    "root-id" to
                        listOf(
                            Cloud139Item("dir-a", "root-id", "作品A", true, 0L, 0L),
                        ),
                    "dir-a" to
                        listOf(
                            Cloud139Item("aud-1", "dir-a", "01 主题曲.flac", false, 2048L, 1700000000000L),
                            Cloud139Item("cov-1", "dir-a", "Cover.JPG", false, 300L, 1700000000000L),
                            Cloud139Item("dj-1", "dir-a", "dlsite.json", false, 50L, 1700000000000L),
                            Cloud139Item("disc-1", "dir-a", "Disc 1", true, 0L, 0L),
                            Cloud139Item("zip-1", "dir-a", "特典.zip", false, 4096L, 1700000000000L),
                        ),
                    "disc-1" to
                        listOf(
                            Cloud139Item("aud-2", "disc-1", "02 各曲.flac", false, 1024L, 1700000001000L),
                        ),
                )
            coEvery { client.resolvePathToFolderId(any(), any()) } returns "root-id"
            coEvery { client.listAllEntries(any(), any()) } answers {
                entriesByFolder[firstArg<String>()].orEmpty()
            }

            val result = Cloud139Scanner(client).scan("/同步盘")
            val byName = result.files.associateBy { it.name }

            assertFalse(result.truncated)
            assertEquals(3, result.files.size)
            assertEquals("/作品A/01 主题曲.flac", byName["01 主题曲.flac"]?.path)
            assertEquals("aud-1:2048:1700000000000", byName["01 主题曲.flac"]?.etag)
            assertEquals("/作品A/Disc 1/02 各曲.flac", byName["02 各曲.flac"]?.path)
            assertEquals("/作品A/特典.zip", byName["特典.zip"]?.path)
            for (file in result.files) {
                assertEquals(coverUrl, file.coverUrl)
                assertEquals("cov-1:300:1700000000000", file.coverStamp)
                assertEquals(dlsiteUrl, file.scannedDoujinUrl)
                assertEquals("dj-1:50:1700000000000", file.scannedDoujinStamp)
            }
            verify { client.rememberFolderPath("/同步盘/作品A/Disc 1", "disc-1") }
            verify { client.flushDirectoryCache() }
        }

    @Test
    fun `scan categorizes extras and merges orphan directory extras into owning album`() =
        runBlocking {
            val client = mockk<Cloud139Client>(relaxed = true)
            val coverUrl = Cloud139Url.buildFileUrl("img-1", "RJ123456 专辑/scan01.png")
            val pdfUrl = Cloud139Url.buildFileUrl("pdf-1", "RJ123456 专辑/Booklet.pdf")
            val videoUrl = Cloud139Url.buildFileUrl("vid-1", "RJ123456 专辑/PV.mp4")
            val txtUrl = Cloud139Url.buildFileUrl("txt-1", "RJ123456 专辑/readme.txt")
            val bonusUrl = Cloud139Url.buildFileUrl("img-2", "RJ123456 专辑/特典/bonus.jpg")
            val noteUrl = Cloud139Url.buildFileUrl("txt-2", "RJ123456 专辑/特典/note.txt")
            val entriesByFolder =
                mapOf(
                    "root-id" to
                        listOf(Cloud139Item("dir-album", "root-id", "RJ123456 专辑", true, 0L, 0L)),
                    "dir-album" to
                        listOf(
                            Cloud139Item("aud-1", "dir-album", "01.flac", false, 100L, 1700000000000L),
                            Cloud139Item("pdf-1", "dir-album", "Booklet.pdf", false, 20L, 0L),
                            Cloud139Item("vid-1", "dir-album", "PV.mp4", false, 30L, 0L),
                            Cloud139Item("img-1", "dir-album", "scan01.png", false, 40L, 1700000000000L),
                            Cloud139Item("txt-1", "dir-album", "readme.txt", false, 10L, 0L),
                            Cloud139Item("dir-extras", "dir-album", "特典", true, 0L, 0L),
                        ),
                    "dir-extras" to
                        listOf(
                            Cloud139Item("img-2", "dir-extras", "bonus.jpg", false, 50L, 0L),
                            Cloud139Item("txt-2", "dir-extras", "note.txt", false, 12L, 0L),
                        ),
                )
            coEvery { client.resolvePathToFolderId(any(), any()) } returns "root-id"
            coEvery { client.listAllEntries(any(), any()) } answers {
                entriesByFolder[firstArg<String>()].orEmpty()
            }

            val result = Cloud139Scanner(client).scan("/")
            assertEquals(1, result.files.size)
            val audio = result.files.single()
            assertEquals("/RJ123456 专辑/01.flac", audio.path)
            assertEquals(coverUrl, audio.coverUrl)
            assertEquals("img-1:40:1700000000000", audio.coverStamp)

            val extrasByUri = audio.extraMedia.associateBy { it.uri.toString() }
            assertEquals(5, audio.extraMedia.size)
            assertEquals(ExtraMediaItem.MediaType.PDF, extrasByUri[pdfUrl]?.type)
            assertEquals(ExtraMediaItem.MediaType.VIDEO, extrasByUri[videoUrl]?.type)
            assertEquals(ExtraMediaItem.MediaType.TXT, extrasByUri[txtUrl]?.type)
            assertEquals(ExtraMediaItem.MediaType.IMAGE, extrasByUri[bonusUrl]?.type)
            assertEquals(ExtraMediaItem.MediaType.TXT, extrasByUri[noteUrl]?.type)
            assertEquals("特典", extrasByUri[bonusUrl]?.parentDirName)
            assertEquals("特典", extrasByUri[noteUrl]?.parentDirName)
        }
}

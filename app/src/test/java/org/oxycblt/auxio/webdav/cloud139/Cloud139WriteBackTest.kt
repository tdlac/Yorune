/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139WriteBackTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import android.net.Uri
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.settings.RemoteBackendMode
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavAlbum
import org.oxycblt.auxio.webdav.doujin.DoujinMetaLoader
import org.oxycblt.auxio.webdav.doujin.LocalDoujinStore
import org.oxycblt.auxio.webdav.doujin.ManualOverrideStore
import org.oxycblt.auxio.webdav.doujin.PendingPaidStore
import org.oxycblt.musikr.Song

class Cloud139WriteBackTest {
    @Test
    fun `normalizeAuthorizationCookie preserves plus signs in base64 tokens`() {
        val rawBase64 = "MTM5MDAwMDAwMDA6YWJjK2RlZitnaGk9PQ=="
        val rawWithPlus = "MTM5MDAwMDAwMDA6YWJj+ZGVm+Z2hp=="

        assertEquals(rawWithPlus, Cloud139PersonalNewWriter.normalizeAuthorizationCookie(rawWithPlus))
        assertEquals(
            rawWithPlus,
            Cloud139PersonalNewWriter.normalizeAuthorizationCookie("Basic $rawWithPlus"),
        )
        assertEquals(
            rawWithPlus,
            Cloud139PersonalNewWriter.normalizeAuthorizationCookie(
                "foo=bar; authorization=Basic%20$rawWithPlus; path=/"
            ),
        )
        assertEquals(
            rawBase64,
            Cloud139PersonalNewWriter.normalizeAuthorizationCookie(
                "a=1; authorization=\"Basic $rawBase64\"; b=2"
            ),
        )
        assertNull(Cloud139PersonalNewWriter.normalizeAuthorizationCookie(""))
        assertNull(Cloud139PersonalNewWriter.normalizeAuthorizationCookie("short"))
        // 严禁把站点埋点 Cookie（如 hecaiyundata2021jssdkcross）误判为登录凭据
        val trackingCookie =
            """hecaiyundata2021jssdkcross={"distinct_id":"1a2263b9975886","first_id":"","props":{}}"""
        assertNull(Cloud139PersonalNewWriter.normalizeAuthorizationCookie(trackingCookie))
        assertNull(Cloud139PersonalNewWriter.extractAuthorizationFromCookieHeader(trackingCookie))
        assertEquals(
            rawWithPlus,
            Cloud139PersonalNewWriter.extractAuthorizationFromCookieHeader(
                "$trackingCookie; authorization=Basic%20$rawWithPlus; path=/"
            ),
        )
    }

    @Test
    fun `extractDownloadUrl ignores json null cdnUrl and falls back to url`() {
        fun mockJson(cdnNull: Boolean, cdnVal: String, urlVal: String): org.json.JSONObject =
            mockk<org.json.JSONObject>().apply {
                every { isNull("cdnUrl") } returns cdnNull
                every { optString("cdnUrl", "") } returns cdnVal
                every { isNull("url") } returns false
                every { optString("url", "") } returns urlVal
            }

        assertEquals(
            "https://cdn.example.com/file.flac",
            Cloud139PersonalNewWriter.extractDownloadUrl(
                mockJson(cdnNull = true, cdnVal = "null", urlVal = "https://cdn.example.com/file.flac")
            ),
        )
        assertEquals(
            "https://cdn.example.com/fallback.mp3",
            Cloud139PersonalNewWriter.extractDownloadUrl(
                mockJson(
                    cdnNull = false,
                    cdnVal = "null",
                    urlVal = "https://cdn.example.com/fallback.mp3",
                )
            ),
        )
        assertEquals(
            "https://fast-cdn.example.com/a.mp3",
            Cloud139PersonalNewWriter.extractDownloadUrl(
                mockJson(
                    cdnNull = false,
                    cdnVal = "https://fast-cdn.example.com/a.mp3",
                    urlVal = "https://slow.example.com/a.mp3",
                )
            ),
        )
    }

    @Test
    fun `isCloud139Album identifies cloud139 albums regardless of backendMode`() {
        val settings = mockk<WebDavSettings>(relaxed = true)
        val loader =
            DoujinMetaLoader(
                settings,
                mockk<LocalDoujinStore>(relaxed = true),
                mockk<PendingPaidStore>(relaxed = true),
            mockk<ManualOverrideStore>(relaxed = true),
                mockk<Cloud139Client>(relaxed = true),
                mockk<Cloud139PersonalNewWriter>(relaxed = true),
            )
        val cloudAlbum =
            albumWithUrl("https://cmcloud139.internal/f/songId123/RJ123456%20Work/01.mp3")
        val webDavAlbum = albumWithUrl("https://alist.example.com/dav/RJ123456%20Work/01.mp3")

        every { settings.backendMode } returns RemoteBackendMode.WEBDAV
        assertTrue(loader.isCloud139Album(cloudAlbum))
        assertFalse(loader.isCloud139Album(webDavAlbum))

        every { settings.backendMode } returns RemoteBackendMode.CLOUD139
        assertTrue(loader.isCloud139Album(cloudAlbum))
        assertFalse(loader.isCloud139Album(webDavAlbum))
    }

    @Test
    fun `metadataRootUrl does not climb into cloud139 fileId segment`() {
        val settings = mockk<WebDavSettings>(relaxed = true)
        val loader =
            DoujinMetaLoader(
                settings,
                mockk<LocalDoujinStore>(relaxed = true),
                mockk<PendingPaidStore>(relaxed = true),
            mockk<ManualOverrideStore>(relaxed = true),
                mockk<Cloud139Client>(relaxed = true),
                mockk<Cloud139PersonalNewWriter>(relaxed = true),
            )
        // Even if the opaque fileId happens to match RJxxxxxx, metadataRootUrl must stay within relative dirs.
        val album =
            albumWithUrl("https://cmcloud139.internal/f/ID_RJ999999/MyWork/Track01.mp3")

        assertEquals(
            "https://cmcloud139.internal/f/ID_RJ999999/MyWork",
            loader.metadataRootUrl(album),
        )
    }

    @Test
    fun `putBytesAndResolveUrl replaces song fileId with uploaded cover fileId`() = runBlocking {
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.cloud139RootPath } returns "/Music"
        val cloud139Client = mockk<Cloud139Client>()
        val writer = mockk<Cloud139PersonalNewWriter>()
        coEvery { cloud139Client.resolvePathToFolderId("/Music/RJ123456 Work") } returns "folder-42"
        every { cloud139Client.invalidateDirectoryCache("folder-42") } returns Unit
        coEvery {
            writer.uploadOrReplaceFileWithId(
                parentFolderId = "folder-42",
                fileName = "cover.jpg",
                bytes = any(),
                contentType = "image/jpeg",
            )
        } returns
            Cloud139PersonalNewWriter.UploadOutcome(
                Cloud139PersonalNewWriter.UploadResult.OK,
                fileId = "cover-file-999",
            )

        val loader =
            DoujinMetaLoader(
                settings,
                mockk<LocalDoujinStore>(relaxed = true),
                mockk<PendingPaidStore>(relaxed = true),
            mockk<ManualOverrideStore>(relaxed = true),
                cloud139Client,
                writer,
            )

        val resolved =
            loader.putBytesAndResolveUrl(
                "https://cmcloud139.internal/f/audio-file-111/RJ123456%20Work/cover.jpg",
                byteArrayOf(1, 2, 3),
            )

        assertEquals(
            "https://cmcloud139.internal/f/cover-file-999/RJ123456%20Work/cover.jpg",
            resolved,
        )
    }

    @Test
    fun `resolveCloud139FileUrl looks up existing cover fileId when knownFileId is absent`() =
        runBlocking {
            val settings = mockk<WebDavSettings>(relaxed = true)
            every { settings.cloud139RootPath } returns "/"
            val cloud139Client = mockk<Cloud139Client>()
            coEvery { cloud139Client.resolvePathToFolderId("/RJ123456") } returns "folder-1"
            coEvery { cloud139Client.listAllEntries("folder-1") } returns
                listOf(
                    Cloud139Item("audio-1", "folder-1", "01.mp3", false, 100L, 0L),
                    Cloud139Item("cover-777", "folder-1", "Cover.jpg", false, 50L, 0L),
                )

            val loader =
                DoujinMetaLoader(
                    settings,
                    mockk<LocalDoujinStore>(relaxed = true),
                    mockk<PendingPaidStore>(relaxed = true),
            mockk<ManualOverrideStore>(relaxed = true),
                    cloud139Client,
                    mockk<Cloud139PersonalNewWriter>(relaxed = true),
                )

            val resolved =
                loader.resolveCloud139FileUrl(
                    "https://cmcloud139.internal/f/audio-1/RJ123456/cover.jpg"
                )

            assertEquals(
                "https://cmcloud139.internal/f/cover-777/RJ123456/cover.jpg",
                resolved,
            )
        }

    private fun albumWithUrl(url: String): WebDavAlbum {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.toString() } returns url
        every { uri.scheme } returns url.substringBefore(':')
        val song = mockk<Song>(relaxed = true)
        every { song.uri } returns uri
        val album = mockk<WebDavAlbum>(relaxed = true)
        every { album.songs } returns listOf(song)
        return album
    }
}

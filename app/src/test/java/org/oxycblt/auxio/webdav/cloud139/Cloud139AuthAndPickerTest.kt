/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139AuthAndPickerTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oxycblt.auxio.playback.service.PlaybackServiceFragment
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.musikr.Song

class Cloud139AuthAndPickerTest {

    @Test
    fun `resolvePreAuthParams starts fresh when no token or uuid exists`() {
        val params = Cloud139AuthClient.resolvePreAuthParams("", "", forcedAuth = false)
        assertNull(params.sendAccessToken)
        assertNull(params.sendUuid)
        assertFalse(params.wireForcedAuth)
        assertFalse(params.checkingPendingUuid)
    }

    @Test
    fun `resolvePreAuthParams sends pending uuid on normal check`() {
        val params =
            Cloud139AuthClient.resolvePreAuthParams(
                accessToken = "",
                authUuid = "pending-uuid-123",
                forcedAuth = false,
            )
        assertNull(params.sendAccessToken)
        assertEquals("pending-uuid-123", params.sendUuid)
        assertFalse(params.wireForcedAuth)
        assertTrue(params.checkingPendingUuid)
    }

    @Test
    fun `resolvePreAuthParams drops stale uuid on forced restart before authorization`() {
        val params =
            Cloud139AuthClient.resolvePreAuthParams(
                accessToken = "",
                authUuid = "stale-uuid-456",
                forcedAuth = true,
            )
        assertNull(params.sendAccessToken)
        assertNull(params.sendUuid)
        assertFalse(params.wireForcedAuth)
        assertFalse(params.checkingPendingUuid)
    }

    @Test
    fun `resolvePreAuthParams sends wireForcedAuth only when already authorized`() {
        val params =
            Cloud139AuthClient.resolvePreAuthParams(
                accessToken = "existing-access-token",
                authUuid = "",
                forcedAuth = true,
            )
        assertNull(params.sendAccessToken)
        assertNull(params.sendUuid)
        assertTrue(params.wireForcedAuth)
        assertFalse(params.checkingPendingUuid)
    }

    @Test
    fun `folder navigator normalizes joins and navigates stack cleanly`() {
        assertEquals("/", Cloud139FolderNavigator.normalizePath(""))
        assertEquals("/", Cloud139FolderNavigator.normalizePath("///"))
        assertEquals("/音乐/同人音声", Cloud139FolderNavigator.normalizePath("  音乐//同人音声/ "))
        assertEquals("/Music", Cloud139FolderNavigator.joinPath("/", "Music"))
        assertEquals("/Music/ASMR", Cloud139FolderNavigator.joinPath("/Music/", "ASMR"))

        val nav = Cloud139FolderNavigator()
        assertEquals("/", nav.currentPath)
        assertFalse(nav.canNavigateUp)
        assertNull(nav.navigateUp())

        val musicFolder = Cloud139Item("id-music", "/", "Music", isFolder = true, 0L, 0L)
        val doujinFolder = Cloud139Item("id-doujin", "id-music", "同人", isFolder = true, 0L, 0L)
        nav.enter(musicFolder)
        assertEquals("/Music", nav.currentPath)
        assertEquals("id-music", nav.current.folderId)
        assertTrue(nav.canNavigateUp)

        nav.enter(doujinFolder)
        assertEquals("/Music/同人", nav.currentPath)
        assertEquals("id-doujin", nav.current.folderId)

        assertEquals("/Music", nav.navigateUp()?.path)
        assertEquals("/", nav.navigateUp()?.path)
        assertFalse(nav.canNavigateUp)
    }

    @Test
    fun `filterAndSortFolders keeps only valid folders sorted case-insensitively`() {
        val entries =
            listOf(
                Cloud139Item("f1", "/", "track.mp3", isFolder = false, 1024L, 0L),
                Cloud139Item("d2", "/", "zeta", isFolder = true, 0L, 0L),
                Cloud139Item("d1", "/", "Alpha", isFolder = true, 0L, 0L),
                Cloud139Item("d3", "/", "beta", isFolder = true, 0L, 0L),
                Cloud139Item("", "/", "NoId", isFolder = true, 0L, 0L),
            )
        val result = Cloud139FolderNavigator.filterAndSortFolders(entries)
        assertEquals(listOf("Alpha", "beta", "zeta"), result.map { it.name })
    }

    @Test
    fun `selectUncachedFileIds filters non-cloud139 urls deduplicates and honors maxCount`() {
        val client = Cloud139Client(mockk<WebDavSettings>(relaxed = true))
        val urls =
            listOf(
                "https://alist.example.com/dav/01.mp3",
                "https://cmcloud139.internal/f/id1/Work/01.mp3",
                "https://cmcloud139.internal/f/id2/Work/02.mp3",
                "https://cmcloud139.internal/f/id1/Work/01.mp3",
                "https://cmcloud139.internal/f/id3/Work/03.mp3",
            )
        assertEquals(listOf("id1", "id2", "id3"), client.selectUncachedFileIds(urls))
        assertEquals(listOf("id1", "id2"), client.selectUncachedFileIds(urls, maxCount = 2))
    }

    @Test
    fun `selectQueuePrefetchUrls prioritizes ahead then behind and skips webdav urls`() {
        fun mockSong(url: String): Song {
            val uri = mockk<Uri>()
            every { uri.toString() } returns url
            val song = mockk<Song>(relaxed = true)
            every { song.uri } returns uri
            return song
        }

        val queue =
            listOf(
                mockSong("https://cmcloud139.internal/f/id0/00.mp3"),
                mockSong("https://cmcloud139.internal/f/id1/01.mp3"),
                mockSong("https://cmcloud139.internal/f/id2/02.mp3"),
                mockSong("https://alist.example.com/dav/03.mp3"),
                mockSong("https://cmcloud139.internal/f/id4/04.mp3"),
                mockSong("https://cmcloud139.internal/f/id5/05.mp3"),
            )

        val picked =
            PlaybackServiceFragment.selectQueuePrefetchUrls(
                queue = queue,
                index = 2,
                aheadCount = 3,
                behindCount = 2,
            )
        assertEquals(
            listOf(
                "https://cmcloud139.internal/f/id4/04.mp3",
                "https://cmcloud139.internal/f/id5/05.mp3",
                "https://cmcloud139.internal/f/id1/01.mp3",
                "https://cmcloud139.internal/f/id0/00.mp3",
            ),
            picked,
        )
    }

    @Test
    fun `Cloud139Client selects personal_new engine when personal credential is present`() {
        val settings = mockk<WebDavSettings>(relaxed = true)
        val client = Cloud139Client(settings)

        every { settings.hasCloud139WriteCredential } returns false
        assertFalse(client.usesPersonalNew)

        every { settings.hasCloud139WriteCredential } returns true
        assertTrue(client.usesPersonalNew)
    }

    @Test
    fun `Cloud139Client caches folder paths case-insensitively and clears cleanly`() {
        val client = Cloud139Client(mockk<WebDavSettings>(relaxed = true))
        assertEquals("/", client.getCachedFolderId("/"))
        assertNull(client.getCachedFolderId("/同步盘/AlbumA"))

        client.rememberFolderPath("/同步盘//AlbumA/", "folder-id-a")
        assertEquals("folder-id-a", client.getCachedFolderId("/同步盘/AlbumA"))
        assertEquals("folder-id-a", client.getCachedFolderId("/同步盘/albuma"))

        client.clearDirectoryCaches()
        assertNull(client.getCachedFolderId("/同步盘/AlbumA"))
        assertEquals("/", client.getCachedFolderId("/"))
    }
}

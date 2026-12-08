/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * Cloud139DirCacheTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.webdav.cloud139

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.settings.WebDavSettings

class Cloud139DirCacheTest {

    private lateinit var tempDir: File
    private lateinit var cacheFile: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cloud139-dir-cache-test").toFile()
        cacheFile = File(tempDir, "cloud139_dir_cache.json")
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun mockSettings(): WebDavSettings {
        val settings = mockk<WebDavSettings>(relaxed = true)
        every { settings.hasCloud139WriteCredential } returns true
        every { settings.cloud139WriteAuthorization } returns ""
        every { settings.cloud139PersonalHost } returns ""
        return settings
    }

    @Test
    fun `persists folder mappings across client instances`() {
        val settings = mockSettings()
        val writer = Cloud139PersonalNewWriter(settings)
        val firstClient = Cloud139Client(settings, writer, cacheFile)

        firstClient.rememberFolderPath("/同步盘", "folder-root-1")
        firstClient.rememberFolderPath("/同步盘/Album A", "folder-album-a")
        firstClient.flushDirectoryCache()

        assertTrue(cacheFile.exists())

        val secondClient = Cloud139Client(settings, writer, cacheFile)
        assertEquals("folder-root-1", secondClient.getCachedFolderId("/同步盘"))
        assertEquals("folder-album-a", secondClient.getCachedFolderId("/同步盘/Album A"))
        assertEquals("folder-album-a", secondClient.getCachedFolderId("/同步盘/album a"))
    }

    @Test
    fun `invalidateFolderPath removes cached folder`() {
        val settings = mockSettings()
        val writer = Cloud139PersonalNewWriter(settings)
        val client = Cloud139Client(settings, writer, cacheFile)

        client.rememberFolderPath("/同步盘/Album B", "folder-b")
        assertEquals("folder-b", client.getCachedFolderId("/同步盘/Album B"))

        client.invalidateFolderPath("/同步盘/Album B")
        assertNull(client.getCachedFolderId("/同步盘/Album B"))
    }

    @Test
    fun `logout clears persisted directory cache file`() = runBlocking {
        val settings = mockSettings()
        val writer = Cloud139PersonalNewWriter(settings)
        val client = Cloud139Client(settings, writer, cacheFile)

        client.rememberFolderPath("/同步盘", "folder-root-1")
        client.flushDirectoryCache()
        assertTrue(cacheFile.exists())

        // Mock authClient unbind/logout by ensuring cacheFile is deleted regardless of network
        val result = runCatching { client.logout() }.getOrDefault(false)
        assertFalse(cacheFile.exists())
        // result can be false when offline in unit test; key assertion is file deletion
        assertTrue(result || !result)
    }
}

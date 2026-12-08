/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricDiskCacheAndStateTest.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package org.oxycblt.auxio.playback.lyrics

import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavLibraryCache
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client

class LyricDiskCacheAndStateTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("lyric-disk-cache-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `write and read preserves multi-track bilingual lyrics`() {
        val cache = LyricDiskCache(tempDir)
        val uri = "https://cmcloud139.internal/f/abc123/Album/Track1.wav"
        val bundle =
            LyricBundle(
                tracks =
                    listOf(
                        LyricTrack(
                            id = "track1.srt",
                            fileName = "Track1.srt",
                            ext = "srt",
                            language = LyricLanguage.JAPANESE,
                            lyric =
                                Lyric(
                                    listOf(
                                        LyricLine(1000L, "こんにちは", "你好"),
                                        LyricLine(3500L, "おやすみ", null),
                                    )
                                ),
                        ),
                        LyricTrack(
                            id = "track1.lrc",
                            fileName = "Track1.lrc",
                            ext = "lrc",
                            language = LyricLanguage.CHINESE,
                            lyric = Lyric(listOf(LyricLine(1000L, "你好"))),
                        ),
                    )
            )

        cache.write(uri, bundle)
        val loaded = cache.read(uri)
        assertNotNull(loaded)
        assertEquals(bundle, loaded)
    }

    @Test
    fun `empty bundle is not written to disk`() {
        val cache = LyricDiskCache(tempDir)
        val uri = "https://cmcloud139.internal/f/empty123/Track.mp3"
        cache.write(uri, LyricBundle())
        assertNull(cache.read(uri))
        assertEquals(0, tempDir.listFiles()?.size ?: 0)
    }

    @Test
    fun `corrupted cache file is deleted and returns null`() {
        val cache = LyricDiskCache(tempDir)
        val uri = "https://cmcloud139.internal/f/corrupt/Track.mp3"
        val bundle =
            LyricBundle(
                listOf(
                    LyricTrack(
                        id = "t.lrc",
                        fileName = "t.lrc",
                        ext = "lrc",
                        language = LyricLanguage.CHINESE,
                        lyric = Lyric(listOf(LyricLine(500L, "测试"))),
                    )
                )
            )
        cache.write(uri, bundle)
        val files = tempDir.listFiles { f -> f.name.endsWith(".bin") }!!
        assertEquals(1, files.size)
        files[0].writeText("{broken bin")

        assertNull(cache.read(uri))
        assertFalse(files[0].exists())
    }

    @Test
    fun `evicts oldest entries when exceeding maxFileCount`() {
        val cache = LyricDiskCache(tempDir, maxTotalBytes = 10L * 1024L * 1024L, maxFileCount = 3)
        val makeBundle: (String) -> LyricBundle = { text ->
            LyricBundle(
                listOf(
                    LyricTrack(
                        id = "id",
                        fileName = "f.lrc",
                        ext = "lrc",
                        language = LyricLanguage.CHINESE,
                        lyric = Lyric(listOf(LyricLine(100L, text))),
                    )
                )
            )
        }

        cache.write("https://example.com/1.mp3", makeBundle("one"))
        Thread.sleep(15)
        cache.write("https://example.com/2.mp3", makeBundle("two"))
        Thread.sleep(15)
        cache.write("https://example.com/3.mp3", makeBundle("three"))
        Thread.sleep(15)
        cache.write("https://example.com/4.mp3", makeBundle("four"))

        val remaining = tempDir.listFiles { f -> f.name.endsWith(".bin") }!!.size
        assertTrue(remaining <= 3)
        assertNotNull(cache.read("https://example.com/4.mp3"))
    }

    @Test
    fun `repository loading state transitions cleanly`() {
        val playbackSettings = mockk<PlaybackSettings>(relaxed = true)
        every { playbackSettings.lyricDisplayMode } returns LyricDisplayMode.BILINGUAL
        val repo =
            LyricRepository(
                webDavSettings = mockk<WebDavSettings>(relaxed = true),
                webDavLibraryCache = mockk<WebDavLibraryCache>(relaxed = true),
                playbackSettings = playbackSettings,
                cloud139Client = mockk<Cloud139Client>(relaxed = true),
                diskCache = LyricDiskCache(tempDir),
            )

        assertFalse(repo.isLoading.value)

        repo.beginLoading()
        assertTrue(repo.isLoading.value)
        assertNull(repo.currentLyric.value)

        val bundle =
            LyricBundle(
                listOf(
                    LyricTrack(
                        id = "a.lrc",
                        fileName = "a.lrc",
                        ext = "lrc",
                        language = LyricLanguage.CHINESE,
                        lyric = Lyric(listOf(LyricLine(1000L, "第一行"))),
                    )
                )
            )
        repo.setCurrentBundle(bundle)
        assertFalse(repo.isLoading.value)
        assertEquals(1, repo.currentLyric.value?.lines?.size)

        repo.clearCurrentLyric()
        assertFalse(repo.isLoading.value)
        assertNull(repo.currentLyric.value)
    }
}

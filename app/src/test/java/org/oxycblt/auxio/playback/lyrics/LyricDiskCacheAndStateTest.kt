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
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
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

    @Test
    fun `subtitle parser preserves endTimeMs for vtt and srt`() {
        val vtt =
            SubtitleParser.parse(
                """
                WEBVTT

                00:00:01.000 --> 00:00:02.500
                こんにちは

                00:00:03.000 --> 00:00:03.000
                 simultaneously

                00:00:04.000 --> 00:00:03.500
                 inverted

                00:00:05.000 -->
                 no end
                """
                    .trimIndent()
            )
        assertEquals(4, vtt.lines.size)
        assertEquals(1000L, vtt.lines[0].timeMs)
        assertEquals("こんにちは", vtt.lines[0].text)
        assertEquals(2500L, vtt.lines[0].endTimeMs)
        assertNull(vtt.lines[1].endTimeMs)
        assertNull(vtt.lines[2].endTimeMs)
        assertNull(vtt.lines[3].endTimeMs)

        val srt =
            SubtitleParser.parse(
                """
                1
                00:00:01,000 --> 00:00:02,500
                你好

                2
                00:00:03,000 --> 00:00:02,000
                倒挂

                3
                00:00:04,000 -->
                无结束时间
                """
                    .trimIndent()
            )
        assertEquals(3, srt.lines.size)
        assertEquals(1000L, srt.lines[0].timeMs)
        assertEquals(2500L, srt.lines[0].endTimeMs)
        assertNull(srt.lines[1].endTimeMs)
        assertNull(srt.lines[2].endTimeMs)

        assertTrue(lyricToSrtText(vtt).contains("00:00:01,000 --> 00:00:02,500"))
        assertEquals(2500L, SubtitleCueCodec.fromLyric(vtt)[0].endMs)
    }

    @Test
    fun `disk cache round-trip preserves endTimeMs for mixed null and non-null lines`() {
        val cache = LyricDiskCache(tempDir)
        val uri = "https://cmcloud139.internal/f/endtime/Track.vtt"
        val bundle =
            LyricBundle(
                listOf(
                    LyricTrack(
                        id = "track.vtt",
                        fileName = "track.vtt",
                        ext = "vtt",
                        language = LyricLanguage.JAPANESE,
                        lyric =
                            Lyric(
                                listOf(
                                    LyricLine(1000L, "台词一", null, 2500L),
                                    LyricLine(3000L, "台词二", "译文", null),
                                    LyricLine(5000L, "台词三", null, 6200L),
                                )
                            ),
                    )
                )
            )

        cache.write(uri, bundle)
        val loaded = cache.read(uri)
        assertNotNull(loaded)
        assertEquals(bundle, loaded)
        assertEquals(2500L, loaded!!.tracks[0].lyric.lines[0].endTimeMs)
        assertNull(loaded.tracks[0].lyric.lines[1].endTimeMs)
        assertEquals(6200L, loaded.tracks[0].lyric.lines[2].endTimeMs)
    }

    @Test
    fun `disk cache reads legacy version 1 entries`() {
        val uri = "https://cmcloud139.internal/f/legacy/Track.lrc"
        val hash =
            MessageDigest.getInstance("SHA-256")
                .digest(uri.toByteArray(StandardCharsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val cacheFile = File(tempDir, "$hash.bin")
        DataOutputStream(FileOutputStream(cacheFile)).use { out ->
            out.writeInt(0x59524C43)
            out.writeInt(1)
            out.writeInt(1)
            writeLegacyString(out, "a.lrc")
            writeLegacyString(out, "a.lrc")
            writeLegacyString(out, "lrc")
            writeLegacyString(out, "CHINESE")
            out.writeInt(1)
            out.writeLong(1000L)
            writeLegacyString(out, "你好")
            out.writeInt(-1)
        }

        val loaded = LyricDiskCache(tempDir).read(uri)
        assertNotNull(loaded)
        assertEquals(1, loaded!!.tracks.size)
        assertEquals(Lyric(listOf(LyricLine(1000L, "你好"))), loaded.tracks[0].lyric)
    }

    private fun writeLegacyString(out: DataOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        out.writeInt(bytes.size)
        out.write(bytes)
    }
}

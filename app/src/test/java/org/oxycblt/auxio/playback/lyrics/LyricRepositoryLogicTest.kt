/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LyricRepositoryLogicTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics

import android.net.Uri
import android.util.LruCache
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.WeakHashMap
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.oxycblt.auxio.playback.PlaybackSettings
import org.oxycblt.auxio.playback.lyrics.ai.LocalSubtitleStore
import org.oxycblt.auxio.settings.WebDavSettings
import org.oxycblt.auxio.webdav.WebDavLibraryCache
import org.oxycblt.auxio.webdav.cloud139.Cloud139Client
import org.oxycblt.auxio.webdav.quark.QuarkClient
import org.oxycblt.auxio.webdav.smb.SmbClient
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

/**
 * 纯 JVM 单测：覆盖 [LyricRepository] 的时间轴偏移叠加/还原、双语轨道切换、内存与磁盘缓存命中/刷新/清空、
 * 当前行状态更新、SRT 序列化以及本地私有 AI 字幕轨与云端轨的合并去重。
 *
 * `android.util.LruCache` 在 `returnDefaultValues = true` 下是空实现，因此用构造拦截器提供按实例隔离的
 * 内存 Map 替身；磁盘缓存由 [TemporaryFolder] 隔离；`LocalSubtitleStore` 以 mockk 替身驱动，不触碰
 * `org.json.JSONObject`。
 */
class LyricRepositoryLogicTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    private val lruBacking = WeakHashMap<LruCache<*, *>, MutableMap<Any?, Any?>>()

    private lateinit var playbackSettings: PlaybackSettings
    private lateinit var localSubtitleStore: LocalSubtitleStore
    private lateinit var diskCache: LyricDiskCache
    private lateinit var repository: LyricRepository

    @Before
    fun setUp() {
        mockkConstructor(LruCache::class)
        every { anyConstructed<LruCache<Any?, Any?>>().get(any()) } answers {
            val cache = self as LruCache<*, *>
            lruBacking[cache]?.get(firstArg())
        }
        every { anyConstructed<LruCache<Any?, Any?>>().put(any(), any()) } answers {
            val cache = self as LruCache<*, *>
            lruBacking.getOrPut(cache) { LinkedHashMap() }[firstArg()] = secondArg()
            null
        }
        every { anyConstructed<LruCache<Any?, Any?>>().remove(any()) } answers {
            val cache = self as LruCache<*, *>
            lruBacking[cache]?.remove(firstArg())
        }
        every { anyConstructed<LruCache<Any?, Any?>>().evictAll() } answers {
            val cache = self as LruCache<*, *>
            lruBacking[cache]?.clear()
            Unit
        }

        playbackSettings =
            mockk<PlaybackSettings>(relaxed = true).also {
                every { it.lyricDisplayMode } returns LyricDisplayMode.BILINGUAL
            }
        localSubtitleStore =
            mockk<LocalSubtitleStore>(relaxed = true).also {
                every { it.getOffsetMs(any()) } returns 0L
                every { it.readTracks(any()) } returns emptyList()
            }
        diskCache = LyricDiskCache(temporaryFolder.newFolder("lyrics-cache"))
        repository = createRepository()
    }

    @After
    fun tearDown() {
        unmockkAll()
        lruBacking.clear()
    }

    private fun createRepository(): LyricRepository =
        LyricRepository(
            webDavSettings = mockk<WebDavSettings>(relaxed = true),
            webDavLibraryCache = mockk<WebDavLibraryCache>(relaxed = true),
            playbackSettings = playbackSettings,
            cloud139Client = mockk<Cloud139Client>(relaxed = true),
            diskCache = diskCache,
            localSubtitleStore = localSubtitleStore,
            smbClient = mockk<SmbClient>(relaxed = true),
            quarkClient = mockk<QuarkClient>(relaxed = true),
        )

    private fun uid(key: String): Music.UID =
        Music.UID.auxio('s', UUID.nameUUIDFromBytes(key.toByteArray(StandardCharsets.UTF_8)))!!

    private fun song(key: String, uriString: String, uriPath: String? = null): Song {
        val uri =
            mockk<Uri>(relaxed = true).also {
                every { it.toString() } returns uriString
                every { it.scheme } returns uriString.substringBefore(':', "")
                every { it.path } returns (uriPath ?: uriString.substringAfter("://", "").substringBefore('?'))
            }
        val knownName =
            mockk<Name.Known>(relaxed = true).also { every { it.raw } returns "Track1" }
        return mockk<Song>(relaxed = true).also {
            every { it.uid } returns uid(key)
            every { it.uri } returns uri
            every { it.name } returns knownName
        }
    }

    private fun localFileUri(file: File): Pair<String, String> {
        val uriString = "file:///" + file.absolutePath.replace('\\', '/').trimStart('/')
        return uriString to file.absolutePath
    }

    private fun track(
        id: String,
        language: LyricLanguage,
        vararg lines: LyricLine,
        ext: String = "srt",
        fileName: String? = "$id.$ext",
    ): LyricTrack = LyricTrack(id, fileName, ext, language, Lyric(lines.toList()))

    @Test
    fun `setSongOffsetMs clamps offset and persists clamped value`() =
        runBlocking {
            val s = song("offset-clamp", "https://example.com/Audio/Track1.flac")
            val source =
                track(
                    LocalSubtitleStore.TRACK_ID_SOURCE,
                    LyricLanguage.JAPANESE,
                    LyricLine(1000L, "おはよう"),
                )
            val translation =
                track(
                    LocalSubtitleStore.TRACK_ID_TRANSLATION,
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "早上好"),
                )
            var storedOffset = 0L
            every { localSubtitleStore.getOffsetMs(s) } answers { storedOffset }
            every { localSubtitleStore.readTracks(s) } returns listOf(source, translation)
            every { localSubtitleStore.setOffsetMs(s, any()) } answers {
                storedOffset = secondArg()
                Unit
            }

            assertEquals(60_000L, repository.setSongOffsetMs(s, 120_000L))
            assertEquals(60_000L, repository.getSongOffsetMs(s))
            verify { localSubtitleStore.setOffsetMs(s, 60_000L) }
            assertEquals(61_000L, repository.currentLyric.value?.lines?.first()?.timeMs)

            assertEquals(-60_000L, repository.setSongOffsetMs(s, -99_999L))
            assertEquals(-60_000L, repository.getSongOffsetMs(s))
            verify { localSubtitleStore.setOffsetMs(s, -60_000L) }
            assertEquals(0L, repository.currentLyric.value?.lines?.first()?.timeMs)

            repository.clearCurrentLyric()
            assertEquals(0L, repository.setSongOffsetMs(s, 0L, updateCurrent = false))
            assertNull(repository.currentLyric.value)
        }

    @Test
    fun `getLyricBundle applies positive offset to private tracks once`() =
        runBlocking {
            val s = song("offset-pos", "https://example.com/Audio/Track1.flac")
            val source =
                track(
                    LocalSubtitleStore.TRACK_ID_SOURCE,
                    LyricLanguage.JAPANESE,
                    LyricLine(1000L, "おはよう", null, 2500L),
                    LyricLine(4000L, "おやすみ"),
                )
            val translation =
                track(
                    LocalSubtitleStore.TRACK_ID_TRANSLATION,
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "早上好"),
                    LyricLine(4000L, "晚安"),
                )
            every { localSubtitleStore.getOffsetMs(s) } returns 1_500L
            every { localSubtitleStore.readTracks(s) } returns listOf(source, translation)

            val first = repository.getLyricBundle(s)
            assertEquals(2, first.tracks.size)
            assertEquals(listOf(2500L, 5500L), first.tracks[0].lyric.lines.map { it.timeMs })
            assertEquals(listOf(2500L, 5500L), first.tracks[1].lyric.lines.map { it.timeMs })
            assertNull(first.tracks[0].lyric.lines[0].endTimeMs)
            assertEquals("おはよう", first.tracks[0].lyric.lines[0].text)
            assertEquals("早上好", first.tracks[1].lyric.lines[0].text)

            assertEquals(first, repository.getCachedBundle(s))
            assertEquals(first, repository.getLyricBundle(s))
            verify(exactly = 1) { localSubtitleStore.readTracks(s) }
        }

    @Test
    fun `resplitSongSubtitles reverse-applies offset before saving split SRT`() =
        runBlocking {
            val uri = "https://example.com/Audio/Track1.flac"
            val s = song("resplit", uri)
            val longLine =
                "私たちは長い間待ち続けました。でも、ようやく会えましたね！"
            val privateSource =
                track(
                    LocalSubtitleStore.TRACK_ID_SOURCE,
                    LyricLanguage.JAPANESE,
                    LyricLine(1000L, longLine),
                )
            val remoteTranslation =
                track("track1.zh.srt", LyricLanguage.CHINESE, LyricLine(1000L, "远程译文"))
            diskCache.write(uri, LyricBundle(listOf(remoteTranslation)))
            every { localSubtitleStore.readTracks(s) } returns listOf(privateSource)
            every { localSubtitleStore.getOffsetMs(s) } returns 2_000L
            every { localSubtitleStore.getMeta(s) } returns null

            val outcome = repository.resplitSongSubtitles(s, maxChars = 26)
            assertEquals(LyricRepository.ResplitOutcome(2, 3, true), outcome)

            val saved = slot<String>()
            verify {
                localSubtitleStore.saveSource(
                    song = s,
                    ext = "srt",
                    content = capture(saved),
                    sourceKind = LocalSubtitleStore.SOURCE_KIND_SPLIT,
                    sourceLang = "ja",
                )
            }
            assertTrue(saved.captured.startsWith("1\n00:00:01,000 --> "))
            assertFalse(saved.captured.contains("00:00:03,000"))
            assertEquals(3000L, repository.currentLyric.value?.lines?.first()?.timeMs)
        }

    @Test
    fun `getLyricBundle merges private AI tracks with disk cached remote tracks and deduplicates`() =
        runBlocking {
            val uri = "https://example.com/Audio/Track1.flac"
            val s = song("dedup-remote", uri)
            val remoteJa =
                track(
                    "track1.ja.srt",
                    LyricLanguage.JAPANESE,
                    LyricLine(1000L, "おはよう"),
                    LyricLine(3000L, "おやすみ"),
                )
            val remoteZh =
                track(
                    "track1.zh.srt",
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "早上好"),
                    LyricLine(3000L, "晚安"),
                )
            diskCache.write(uri, LyricBundle(listOf(remoteJa, remoteZh)))
            val privateTranslation =
                track(
                    LocalSubtitleStore.TRACK_ID_TRANSLATION,
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "早上好"),
                    LyricLine(3000L, "晚安"),
                )
            every { localSubtitleStore.readTracks(s) } returns listOf(privateTranslation)

            val merged = repository.getLyricBundle(s)
            assertEquals(2, merged.tracks.size)
            assertEquals(
                setOf(LocalSubtitleStore.TRACK_ID_TRANSLATION, "track1.ja.srt"),
                merged.tracks.map { it.id }.toSet(),
            )

            val distinctTranslation =
                track(
                    LocalSubtitleStore.TRACK_ID_TRANSLATION,
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "AI 译文"),
                    LyricLine(3000L, "晚安"),
                )
            every { localSubtitleStore.readTracks(s) } returns listOf(distinctTranslation)
            val refreshed = repository.reloadSong(s, updateCurrent = false)
            assertEquals(3, refreshed.tracks.size)
            assertEquals(refreshed, repository.getCachedBundle(s))
        }

    @Test
    fun `invalidateSong and clearMemoryCache only clear memory cache`() =
        runBlocking {
            val uri = "https://example.com/Audio/Track1.flac"
            val s = song("invalidate", uri)
            val initial =
                LyricBundle(
                    listOf(
                        track("track1.ja.srt", LyricLanguage.JAPANESE, LyricLine(1000L, "おはよう"))
                    )
                )
            diskCache.write(uri, initial)

            assertEquals(initial, repository.getLyricBundle(s))
            assertEquals(initial, repository.getCachedBundle(s))

            repository.invalidateSong(s)
            assertNull(repository.getCachedBundle(s))

            val updated =
                LyricBundle(
                    listOf(
                        track(
                            "track1.ja.srt",
                            LyricLanguage.JAPANESE,
                            LyricLine(1000L, "新しいおはよう"),
                        )
                    )
                )
            diskCache.write(uri, updated)
            assertEquals(updated, repository.getLyricBundle(s))
            assertEquals(updated, repository.getCachedBundle(s))

            repository.clearMemoryCache()
            assertNull(repository.getCachedBundle(s))
            assertEquals(updated, diskCache.read(uri))
        }

    @Test
    fun `reloadSong refreshes stale memory cache and current lyric`() =
        runBlocking {
            val audio = File(temporaryFolder.newFolder("reload-songs"), "Track1.flac")
            audio.writeText("")
            val (uriString, path) = localFileUri(audio)
            val s = song("reload", uriString, path)
            val privateTrack =
                track(
                    LocalSubtitleStore.TRACK_ID_SOURCE,
                    LyricLanguage.JAPANESE,
                    LyricLine(1000L, "旧版原文"),
                )
            every { localSubtitleStore.readTracks(s) } returns listOf(privateTrack)

            val first = repository.getLyricBundle(s)
            repository.setCurrentBundle(first)
            assertEquals("旧版原文", repository.currentLyric.value?.lines?.first()?.text)

            every { localSubtitleStore.readTracks(s) } returns
                listOf(privateTrack.copy(lyric = Lyric(listOf(LyricLine(1000L, "新版原文")))))
            assertEquals(first, repository.getCachedBundle(s))

            val reloaded = repository.reloadSong(s)
            assertEquals("新版原文", reloaded.tracks.single().lyric.lines.single().text)
            assertEquals(reloaded, repository.getCachedBundle(s))
            assertEquals("新版原文", repository.currentLyric.value?.lines?.first()?.text)

            every { localSubtitleStore.readTracks(s) } returns
                listOf(privateTrack.copy(lyric = Lyric(listOf(LyricLine(1000L, "终版原文")))))
            val silentReload = repository.reloadSong(s, updateCurrent = false)
            assertEquals("终版原文", silentReload.tracks.single().lyric.lines.single().text)
            assertEquals("新版原文", repository.currentLyric.value?.lines?.first()?.text)
        }

    @Test
    fun `setCurrentBundle and selectSingleTrack switch primary and secondary tracks`() {
        val ja = track("ja.srt", LyricLanguage.JAPANESE, LyricLine(1000L, "おはよう"))
        val zh = track("zh.lrc", LyricLanguage.CHINESE, LyricLine(1000L, "早上好"), ext = "lrc")
        val en = track("en.vtt", LyricLanguage.ENGLISH, LyricLine(1000L, "Good morning"), ext = "vtt")
        repository.setCurrentBundle(LyricBundle(listOf(zh, en, ja)))

        assertEquals(LyricDisplayMode.BILINGUAL, repository.displayMode.value)
        assertNull(repository.selectedTrackId.value)
        assertEquals("おはよう", repository.currentLyric.value?.lines?.first()?.text)
        assertEquals("早上好", repository.currentLyric.value?.lines?.first()?.translation)
        assertNull(repository.resolvedLyric.value.activeTrack)

        repository.selectSingleTrack(ja.id)
        assertEquals(LyricDisplayMode.ORIGINAL_ONLY, repository.displayMode.value)
        assertNull(repository.selectedTrackId.value)
        assertEquals("おはよう", repository.currentLyric.value?.lines?.first()?.text)
        assertNull(repository.currentLyric.value?.lines?.first()?.translation)
        assertEquals(ja.id, repository.resolvedLyric.value.activeTrack?.id)

        repository.selectSingleTrack(zh.id)
        assertEquals(LyricDisplayMode.TRANSLATION_ONLY, repository.displayMode.value)
        assertEquals("早上好", repository.currentLyric.value?.lines?.first()?.text)
        assertEquals(zh.id, repository.resolvedLyric.value.activeTrack?.id)

        repository.selectSingleTrack(en.id)
        assertEquals(LyricDisplayMode.TRANSLATION_ONLY, repository.displayMode.value)
        assertEquals(en.id, repository.selectedTrackId.value)
        assertEquals("Good morning", repository.currentLyric.value?.lines?.first()?.text)
        assertEquals(en.id, repository.resolvedLyric.value.activeTrack?.id)

        repository.setDisplayMode(LyricDisplayMode.BILINGUAL)
        assertNull(repository.selectedTrackId.value)
        assertEquals("おはよう", repository.currentLyric.value?.lines?.first()?.text)
        assertEquals("早上好", repository.currentLyric.value?.lines?.first()?.translation)
    }

    @Test
    fun `onLyricDisplayModeChanged resets selected track and recomputes active lyric`() {
        var mode = LyricDisplayMode.BILINGUAL
        every { playbackSettings.lyricDisplayMode } answers { mode }
        val ja = track("ja.srt", LyricLanguage.JAPANESE, LyricLine(1000L, "おはよう"))
        val zh = track("zh.lrc", LyricLanguage.CHINESE, LyricLine(1000L, "早上好"), ext = "lrc")
        val en = track("en.vtt", LyricLanguage.ENGLISH, LyricLine(1000L, "Good morning"), ext = "vtt")
        repository.setCurrentBundle(LyricBundle(listOf(zh, en, ja)))

        repository.selectSingleTrack(en.id)
        assertEquals(en.id, repository.selectedTrackId.value)

        mode = LyricDisplayMode.ORIGINAL_ONLY
        repository.onLyricDisplayModeChanged()
        assertEquals(LyricDisplayMode.ORIGINAL_ONLY, repository.displayMode.value)
        assertNull(repository.selectedTrackId.value)
        assertEquals(ja.lyric, repository.currentLyric.value)
        assertEquals(ja.id, repository.resolvedLyric.value.activeTrack?.id)

        repository.selectSingleTrack(en.id)
        repository.onLyricDisplayModeChanged()
        assertEquals(en.id, repository.selectedTrackId.value)
    }

    @Test
    fun `updateCurrentLine and clearCurrentLyric manage line and selection state`() {
        val ja = track("ja.srt", LyricLanguage.JAPANESE, LyricLine(1000L, "おはよう"))
        val zh = track("zh.lrc", LyricLanguage.CHINESE, LyricLine(1000L, "早上好"), ext = "lrc")
        val en = track("en.vtt", LyricLanguage.ENGLISH, LyricLine(1000L, "Good morning"), ext = "vtt")
        repository.setCurrentBundle(LyricBundle(listOf(zh, en, ja)))
        repository.selectSingleTrack(en.id)

        val first = LyricLine(1000L, "第一行")
        val second = LyricLine(2000L, "第二行")
        val third = LyricLine(3000L, "第三行")
        repository.updateCurrentLine(first, second)
        assertEquals(first, repository.currentLyricLine.value)
        assertEquals(second, repository.nextLyricLine.value)

        repository.updateCurrentLine(third)
        assertEquals(third, repository.currentLyricLine.value)
        assertNull(repository.nextLyricLine.value)

        repository.clearCurrentLyric()
        assertFalse(repository.isLoading.value)
        assertTrue(repository.currentLyricBundle.value.isEmpty)
        assertNull(repository.selectedTrackId.value)
        assertEquals(Lyric(), repository.resolvedLyric.value.lyric)
        assertNull(repository.currentLyric.value)
        assertNull(repository.currentLyricLine.value)
        assertNull(repository.nextLyricLine.value)

        repository.updateCurrentLine(first, second)
        repository.beginLoading()
        assertTrue(repository.isLoading.value)
        assertNull(repository.currentLyricLine.value)
        assertNull(repository.nextLyricLine.value)
    }

    @Test
    fun `lyricToSrtText serializes clamped explicit and inferred end times`() {
        assertEquals("", lyricToSrtText(Lyric()))
        assertEquals("01:01:01,234", formatSrtTimeMs(3_661_234L))
        assertEquals("00:00:00,000", formatSrtTimeMs(-1L))

        val lyric =
            Lyric(
                listOf(
                    LyricLine(-500L, " 起始钳制 ", null, 900L),
                    LyricLine(1000L, "显式结束", null, 2500L),
                    LyricLine(3000L, "推断结束"),
                    LyricLine(8000L, "同刻下一行"),
                    LyricLine(8000L, "末行", null, 100L),
                )
            )
        val expected =
            buildString {
                append("1\n00:00:00,000 --> 00:00:00,900\n起始钳制\n\n")
                append("2\n00:00:01,000 --> 00:00:02,500\n显式结束\n\n")
                append("3\n00:00:03,000 --> 00:00:07,990\n推断结束\n\n")
                append("4\n00:00:08,000 --> 00:00:11,000\n同刻下一行\n\n")
                append("5\n00:00:08,000 --> 00:00:12,000\n末行\n\n")
            }
        assertEquals(expected, lyricToSrtText(lyric))
    }

    @Test
    fun `lyricToSrtText round-trips through SubtitleParser`() {
        val lyric =
            Lyric(
                listOf(
                    LyricLine(1000L, "第一行", null, 2500L),
                    LyricLine(3000L, "第二行", null, 4200L),
                    LyricLine(5000L, "第三行"),
                )
            )
        val parsed = SubtitleParser.parse(lyricToSrtText(lyric))
        assertEquals(3, parsed.lines.size)
        assertEquals(1000L, parsed.lines[0].timeMs)
        assertEquals(2500L, parsed.lines[0].endTimeMs)
        assertEquals("第一行", parsed.lines[0].text)
        assertEquals(4200L, parsed.lines[1].endTimeMs)
        assertEquals(9000L, parsed.lines[2].endTimeMs)
    }

    @Test
    fun `prepareSourceTrackForTranslation prefers local source track and skips cloud copy`() =
        runBlocking {
            val s = song("local-source", "https://example.com/Cloud/Track1.flac")
            val source =
                track(
                    LocalSubtitleStore.TRACK_ID_SOURCE,
                    LyricLanguage.JAPANESE,
                    LyricLine(1000L, "私有原文"),
                )
            val translation =
                track(
                    LocalSubtitleStore.TRACK_ID_TRANSLATION,
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "AI 译文"),
                )
            every { localSubtitleStore.readTracks(s) } returns listOf(translation, source)

            assertEquals(source, repository.prepareSourceTrackForTranslation(s))
            verify(exactly = 0) { localSubtitleStore.readSourceRaw(any()) }
            verify(exactly = 0) {
                localSubtitleStore.saveSource(any(), any(), any(), any(), any())
            }
        }

    @Test
    fun `prepareSourceTrackForTranslation strips AI offset before saving cloud copy`() =
        runBlocking {
            val uri = "https://example.com/Cloud/Track1.flac"
            val s = song("cloud-copy", uri)
            val remoteJa =
                track("track1.ja.srt", LyricLanguage.JAPANESE, LyricLine(1000L, "おはよう"))
            val remoteZh =
                track("track1.zh.srt", LyricLanguage.CHINESE, LyricLine(1000L, "早上好"))
            diskCache.write(uri, LyricBundle(listOf(remoteJa, remoteZh)))
            every { localSubtitleStore.getOffsetMs(s) } returns 2_000L
            every { localSubtitleStore.readSourceRaw(s) } returns null

            val candidate = repository.prepareSourceTrackForTranslation(s)
            assertNotNull(candidate)
            assertEquals(1000L, candidate!!.lyric.lines.single().timeMs)
            assertEquals("おはよう", candidate.lyric.lines.single().text)

            val saved = slot<String>()
            verify {
                localSubtitleStore.saveSource(
                    song = s,
                    ext = "srt",
                    content = capture(saved),
                    sourceKind = LocalSubtitleStore.SOURCE_KIND_CLOUD_COPY,
                    sourceLang = "ja",
                )
            }
            assertTrue(saved.captured.contains("00:00:01,000"))
            assertFalse(saved.captured.contains("00:00:03,000"))
        }

    @Test
    fun `getLyricBundle early-returns private source and translation tracks without disk cache`() =
        runBlocking {
            val uri = "https://example.com/Cloud/Track1.flac"
            val s = song("private-only", uri)
            val source =
                track(
                    LocalSubtitleStore.TRACK_ID_SOURCE,
                    LyricLanguage.JAPANESE,
                    LyricLine(1000L, "私有原文"),
                )
            val translation =
                track(
                    LocalSubtitleStore.TRACK_ID_TRANSLATION,
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "AI 译文"),
                )
            every { localSubtitleStore.readTracks(s) } returns listOf(source, translation)

            val bundle = repository.getLyricBundle(s)
            assertEquals(listOf(source, translation), bundle.tracks)
            assertNull(diskCache.read(uri))
        }

    @Test
    fun `getLyricBundle merges local sidecar files with private AI tracks and applies offset`() =
        runBlocking {
            val dir = temporaryFolder.newFolder("sidecar-merge")
            val audio = File(dir, "Track1.flac").also { it.writeText("") }
            File(dir, "Track1.ja.srt")
                .writeText("1\n00:00:01,000 --> 00:00:02,000\nおはよう\n")
            File(dir, "Track1.zh.lrc").writeText("[00:01.00]早上好\n")
            val (uriString, path) = localFileUri(audio)
            val s = song("local-merge", uriString, path)
            val privateTranslation =
                track(
                    LocalSubtitleStore.TRACK_ID_TRANSLATION,
                    LyricLanguage.CHINESE,
                    LyricLine(1000L, "AI 译文"),
                )
            every { localSubtitleStore.readTracks(s) } returns listOf(privateTranslation)
            every { localSubtitleStore.getOffsetMs(s) } returns 1_000L

            val bundle = repository.getLyricBundle(s)
            assertEquals(3, bundle.tracks.size)
            assertEquals(
                setOf("track1.ja.srt", "track1.zh.lrc", LocalSubtitleStore.TRACK_ID_TRANSLATION),
                bundle.tracks.map { it.id }.toSet(),
            )
            assertTrue(
                bundle.tracks.all { t -> t.lyric.lines.all { it.timeMs == 2000L } }
            )
            assertNull(diskCache.read(uriString))
        }
}

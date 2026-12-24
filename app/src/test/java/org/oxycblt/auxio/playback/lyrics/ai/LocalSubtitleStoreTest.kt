/*
 * Copyright (c) 2026 tdlac / Yorune contributors
 * LocalSubtitleStoreTest.kt is part of Auxio.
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

package org.oxycblt.auxio.playback.lyrics.ai

import android.content.Context
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkAll
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.json.JSONObject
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
import org.oxycblt.auxio.playback.lyrics.LyricLanguage
import org.oxycblt.auxio.webdav.cloud139.Cloud139Url
import org.oxycblt.auxio.webdav.quark.QuarkUrl
import org.oxycblt.auxio.webdav.smb.SmbUrl
import org.oxycblt.musikr.Song
import org.oxycblt.musikr.tag.Name

/**
 * 纯 JVM 单测：用 [TemporaryFolder] 隔离 `filesDir`，用 mockk 构造拦截器替身
 * `org.json.JSONObject`（mockable android.jar 中该类为桩实现），其余字幕文件读写、
 * 解析、备份列表与路径安全校验均为真实逻辑。
 */
class LocalSubtitleStoreTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    private val metaFields = LinkedHashMap<String, Any?>()

    @Before
    fun setUp() {
        val jsonChain = mockk<JSONObject>()
        every { jsonChain.put(any<String>(), any<Any>()) } answers {
            metaFields[firstArg()] = secondArg()
            jsonChain
        }
        every { jsonChain.put(any<String>(), any<Boolean>()) } answers {
            metaFields[firstArg()] = secondArg()
            jsonChain
        }
        every { jsonChain.put(any<String>(), any<Long>()) } answers {
            metaFields[firstArg()] = secondArg()
            jsonChain
        }
        every { jsonChain.toString() } returns "{}"

        mockkConstructor(JSONObject::class)
        every { anyConstructed<JSONObject>().put(any<String>(), any<Any>()) } answers {
            metaFields[firstArg()] = secondArg()
            jsonChain
        }
        every { anyConstructed<JSONObject>().put(any<String>(), any<Boolean>()) } answers {
            metaFields[firstArg()] = secondArg()
            jsonChain
        }
        every { anyConstructed<JSONObject>().put(any<String>(), any<Long>()) } answers {
            metaFields[firstArg()] = secondArg()
            jsonChain
        }
        every { anyConstructed<JSONObject>().optString(any()) } answers {
            metaFields[firstArg()] as? String ?: ""
        }
        every { anyConstructed<JSONObject>().optLong(any(), any()) } answers {
            (metaFields[firstArg()] as? Long) ?: secondArg()
        }
    }

    @After
    fun tearDown() {
        unmockkAll()
        metaFields.clear()
    }

    private fun context(): Context =
        mockk<Context>().also { every { it.filesDir } returns temporaryFolder.root }

    private fun store(): LocalSubtitleStore = LocalSubtitleStore(context())

    private fun song(uri: String, name: String = "测试曲目"): Song {
        val parsed = mockk<Uri>(relaxed = true)
        every { parsed.toString() } returns uri
        every { parsed.scheme } returns uri.substringBefore(':', "")
        val path = "/" + uri.substringAfter("://", "").substringBefore('?').substringBefore('#').trimStart('/')
        every { parsed.path } returns path
        val knownName = mockk<Name.Known>(relaxed = true)
        every { knownName.raw } returns name
        return mockk<Song>(relaxed = true).also {
            every { it.uri } returns parsed
            every { it.name } returns knownName
        }
    }

    private fun expectedKey(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)

    private val japaneseSrt =
        "1\n00:00:01,000 --> 00:00:03,000\nこんにちは世界\n\n" +
            "2\n00:00:04,000 --> 00:00:06,000\n日本語の歌詞\n"

    private val chineseSrt =
        "1\n00:00:01,000 --> 00:00:03,000\n你好，世界\n\n" +
            "2\n00:00:04,000 --> 00:00:06,000\n中文译文\n"

    private val japaneseLrc = "[00:01.00]二番目の歌詞\n[00:02.00]終わり\n"

    // --- 1. 写入 / 读取 / 覆盖 / 删除 / 列出 ---

    @Test
    fun saveSource_persistsRawAndParsesTaggedSourceTrack() {
        val store = store()
        val target = song("file:///music/a.flac", "Test Song")

        store.saveSource(
            target,
            ext = ".SRT",
            content = japaneseSrt,
            sourceKind = LocalSubtitleStore.SOURCE_KIND_TINGWU,
            sourceLang = "ja",
        )

        val raw = store.readSourceRaw(target)
        assertNotNull(raw)
        assertEquals(japaneseSrt, raw!!.content)
        assertEquals("srt", raw.ext)
        assertEquals("source.srt", raw.fileName)

        val tracks = store.readTracks(target)
        assertEquals(1, tracks.size)
        assertEquals(LocalSubtitleStore.TRACK_ID_SOURCE, tracks[0].id)
        assertEquals("通义听悟.srt", tracks[0].fileName)
        assertEquals("srt", tracks[0].ext)
        assertEquals(LyricLanguage.JAPANESE, tracks[0].language)
        assertEquals(listOf("こんにちは世界", "日本語の歌詞"), tracks[0].lyric.lines.map { it.text })

        val meta = store.getMeta(target)
        assertNotNull(meta)
        assertEquals("Test Song", meta!!.songName)
        assertEquals(LocalSubtitleStore.SOURCE_KIND_TINGWU, meta.sourceKind)
        assertEquals("srt", meta.sourceExt)
        assertEquals("ja", meta.sourceLang)
        assertTrue(meta.hasSource)
        assertFalse(meta.hasTranslation)
    }

    @Test
    fun saveSource_overwriteWithDifferentExtRemovesStaleSource() {
        val store = store()
        val target = song("file:///music/overwrite.flac")
        val dir = File(temporaryFolder.root, LocalSubtitleStore.DIR_NAME + "/" + store.stableKey(target))

        store.saveSource(target, "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU)
        assertTrue(File(dir, "source.srt").isFile)

        store.saveSource(target, "lrc", japaneseLrc, LocalSubtitleStore.SOURCE_KIND_CLOUD_COPY, "ja")

        assertFalse("旧后缀原文必须清理，避免读取歧义", File(dir, "source.srt").exists())
        assertTrue(File(dir, "source.lrc").isFile)
        val raw = store.readSourceRaw(target)
        assertEquals(japaneseLrc, raw?.content)
        assertEquals("lrc", raw?.ext)
        assertEquals("云端原文.lrc", store.readTracks(target).single().fileName)
        assertEquals(1, store.allBackupFiles().count { it.first.endsWith("/source.lrc") })
        assertEquals(0, store.allBackupFiles().count { it.first.endsWith("/source.srt") })
    }

    @Test
    fun saveTranslation_addsParallelTrackWithoutDisturbingSource() {
        val store = store()
        val target = song("file:///music/bilingual.flac")

        store.saveSource(target, "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_LOCAL_COPY, "ja")
        store.saveTranslation(target, chineseSrt, "deepseek-chat")

        val tracks = store.readTracks(target)
        assertEquals(2, tracks.size)
        assertEquals(LocalSubtitleStore.TRACK_ID_SOURCE, tracks[0].id)
        assertEquals(LocalSubtitleStore.TRACK_ID_TRANSLATION, tracks[1].id)
        assertEquals("AI 译文.srt", tracks[1].fileName)
        assertEquals("srt", tracks[1].ext)
        assertEquals(LyricLanguage.CHINESE, tracks[1].language)
        assertEquals(listOf("你好，世界", "中文译文"), tracks[1].lyric.lines.map { it.text })
        assertEquals(japaneseSrt, store.readSourceRaw(target)?.content)
        assertEquals("deepseek-chat", store.getMeta(target)?.translationModel)
        assertTrue(store.getMeta(target)!!.hasTranslation)
    }

    @Test
    fun saveTranslation_overwriteReplacesContentWithoutDuplicatingTrack() {
        val store = store()
        val target = song("file:///music/retranslated.flac")
        val second = "1\n00:00:01,000 --> 00:00:02,000\n修订后的译文\n"

        store.saveTranslation(target, chineseSrt, "model-v1")
        store.saveTranslation(target, second, "model-v2")

        val tracks = store.readTracks(target)
        assertEquals(1, tracks.size)
        assertEquals(LocalSubtitleStore.TRACK_ID_TRANSLATION, tracks[0].id)
        assertEquals(listOf("修订后的译文"), tracks[0].lyric.lines.map { it.text })
        assertEquals("model-v2", store.getMeta(target)?.translationModel)
    }

    @Test
    fun deleteSong_removesOnlyTargetSongFiles() {
        val store = store()
        val first = song("file:///music/first.flac")
        val second = song("file:///music/second.flac")
        store.saveSource(first, "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU)
        store.saveTranslation(first, chineseSrt, "m1")
        store.saveSource(second, "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU)

        assertTrue(store.deleteSong(first))

        assertNull(store.getMeta(first))
        assertTrue(store.readTracks(first).isEmpty())
        assertNull(store.readSourceRaw(first))
        assertEquals(1, store.readTracks(second).size)
        assertEquals(japaneseSrt, store.readSourceRaw(second)?.content)
        assertTrue(store.allBackupFiles().all { !it.first.startsWith(store.stableKey(first) + "/") })
        assertTrue("重复删除幂等不报错", store.deleteSong(first))
    }

    @Test
    fun clearAll_resetsStatsAndBackupListing() {
        val store = store()
        assertEquals(LocalSubtitleStats(0, 0L), store.stats())

        store.saveSource(song("file:///music/stats.flac"), "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU)
        store.saveTranslation(song("file:///music/stats.flac"), chineseSrt, "m")
        val key = store.stableKey(song("file:///music/stats.flac"))
        val expectedBytes =
            File(temporaryFolder.root, LocalSubtitleStore.DIR_NAME + "/" + key)
                .listFiles()!!
                .filter { it.isFile }
                .sumOf { it.length() }
        assertEquals(LocalSubtitleStats(1, expectedBytes), store.stats())

        store.clearAll()

        assertEquals(LocalSubtitleStats(0, 0L), store.stats())
        assertTrue(store.allBackupFiles().isEmpty())
        assertTrue(store.readTracks(song("file:///music/stats.flac")).isEmpty())
    }

    // --- 2. 多语言/多来源隔离与键名稳定性 ---

    @Test
    fun stableKey_isStableForSameUriAndCanonicalForFileAndHttp() {
        val store = store()
        val fileUri = "file:///music/artist/01.flac"
        val key = store.stableKey(song(fileUri))

        assertTrue(Regex("^[0-9a-f]{32}$").matches(key))
        assertEquals(expectedKey("local|/music/artist/01.flac"), key)
        assertEquals(key, store.stableKey(song(fileUri, name = "另一个 Song 实例")))
        assertFalse(key == store.stableKey(song("file:///music/artist/02.flac")))

        val http = "https://dav.example.com/music/01.flac?token=expiring-1"
        val httpOtherQuery = "https://dav.example.com/music/01.flac?token=expiring-2"
        assertEquals(expectedKey("http|https://dav.example.com/music/01.flac"), store.stableKey(song(http)))
        assertEquals(store.stableKey(song(http)), store.stableKey(song(httpOtherQuery)))
        assertFalse(key == store.stableKey(song(http)))
    }

    @Test
    fun stableKey_isolatesCloudSourcesAndIgnoresVolatileFileIds() {
        val store = store()
        val path = "/Album/track.flac"
        val cloudA = store.stableKey(song(Cloud139Url.buildFileUrl("fid-A", path)))
        val cloudB = store.stableKey(song(Cloud139Url.buildFileUrl("fid-B", path)))
        val quark = store.stableKey(song(QuarkUrl.buildFileUrl("fid-A", path)))
        val smb = store.stableKey(song(SmbUrl.buildFileUrl("share", path)))

        assertEquals("同一相对路径不随 fileId 漂移", cloudA, cloudB)
        assertEquals(3, setOf(cloudA, quark, smb).size)
        listOf(cloudA, quark, smb).forEach { assertTrue(Regex("^[0-9a-f]{32}$").matches(it)) }
    }

    @Test
    fun distinctSongsWithDifferentLanguagesAndSourcesKeepIsolatedSubtitles() {
        val store = store()
        val jaSong = song("cloud139:///music/same.flac")
        val enSong = song("file:///music/same.flac")
        store.saveSource(jaSong, "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU, "ja")
        store.saveSource(enSong, "vtt", "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHello world\n", LocalSubtitleStore.SOURCE_KIND_CLOUD_COPY, "en")
        store.saveTranslation(jaSong, chineseSrt, "m")

        assertEquals(2, store.readTracks(jaSong).size)
        assertEquals(1, store.readTracks(enSong).size)
        assertEquals(LocalSubtitleStore.TRACK_ID_SOURCE, store.readTracks(enSong)[0].id)
        assertEquals("vtt", store.readTracks(enSong)[0].ext)
        assertEquals(LyricLanguage.ENGLISH, store.readTracks(enSong)[0].language)
        assertEquals(japaneseSrt, store.readSourceRaw(jaSong)?.content)
        assertEquals("Hello world", store.readTracks(enSong)[0].lyric.lines.single().text)
        assertEquals(2, store.stats().songCount)
    }

    // --- 3. restoreBackupFile 安全拦截 ---

    @Test
    fun restoreBackupFile_acceptsWhiteListedPathsAndMakesTracksReadable() {
        val store = store()
        val key = store.stableKey(song("file:///music/restored.flac"))
        val japaneseBytes = japaneseSrt.toByteArray(StandardCharsets.UTF_8)
        val chineseBytes = chineseSrt.toByteArray(StandardCharsets.UTF_8)

        assertTrue(store.restoreBackupFile("$key/source.srt", japaneseBytes))
        assertTrue(store.restoreBackupFile("$key/translated.zh.srt", chineseBytes))
        assertTrue(store.restoreBackupFile("$key/meta.json", "{}".toByteArray(StandardCharsets.UTF_8)))

        val tracks = store.readTracks(song("file:///music/restored.flac"))
        assertEquals(2, tracks.size)
        assertEquals(japaneseSrt, store.readSourceRaw(song("file:///music/restored.flac"))?.content)
        val names = store.allBackupFiles().map { it.first }.toSet()
        assertEquals(setOf("$key/meta.json", "$key/source.srt", "$key/translated.zh.srt"), names)
    }

    @Test
    fun restoreBackupFile_rejectsTraversalAndNonWhitelistedNames() {
        val store = store()
        val key = store.stableKey(song("file:///music/guard.flac"))
        val upperKey = key.uppercase()
        val payload = "evil".toByteArray(StandardCharsets.UTF_8)
        val malicious =
            listOf(
                "../escape.srt",
                "$key/../escape.srt",
                "$key/../../escape.srt",
                "../$key/source.srt",
                "$key/sub/source.srt",
                "/source.srt",
                "$key/",
                "",
                "$upperKey/source.srt",
                "short/source.srt",
                "${"a".repeat(32)}/source.srt.tmp",
                "$key/evil.srt",
                "$key/source.exe",
                "$key/%2e%2e/source.srt",
            )

        malicious.forEach { path ->
            assertFalse("恶意或非法备份路径必须被拦截: $path", store.restoreBackupFile(path, payload))
        }

        assertEquals(
            "不得在 filesDir 下创建任何子目录",
            emptyList<File>(),
            File(temporaryFolder.root, LocalSubtitleStore.DIR_NAME).listFiles()?.toList().orEmpty(),
        )
        assertTrue(
            "不得向临时目录根目录逃逸写文件",
            temporaryFolder.root.listFiles().isNullOrEmpty(),
        )
    }

    @Test
    fun allBackupFiles_filtersOutTmpFilesAndInvalidDirectories() {
        val store = store()
        val target = song("file:///music/backup.flac")
        store.saveSource(target, "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU)
        store.saveTranslation(target, chineseSrt, "m")
        val key = store.stableKey(target)
        val dir = File(temporaryFolder.root, LocalSubtitleStore.DIR_NAME + "/" + key)

        File(dir, "source.srt.tmp").writeText("half-written")
        File(dir, "stray.txt").writeText("not allowed")
        val badDir = File(temporaryFolder.root, LocalSubtitleStore.DIR_NAME + "/not-a-key")
        badDir.mkdirs()
        File(badDir, "source.srt").writeText("should be ignored")

        val entries = store.allBackupFiles()
        assertEquals(
            setOf("$key/meta.json", "$key/source.srt", "$key/translated.zh.srt"),
            entries.map { it.first }.toSet(),
        )
        assertTrue(entries.all { it.first.split('/').size == 2 && it.second.length() > 0 })
    }

    // --- 4. 空内容 / 超长名 / 特殊 URI 边界 ---

    @Test
    fun emptyAndBlankContent_doNotCrashAndYieldNoTracks() {
        val store = store()
        val target = song("file:///music/empty.flac")

        store.saveSource(target, "srt", "", LocalSubtitleStore.SOURCE_KIND_TINGWU)
        store.saveTranslation(target, "", "m")

        assertTrue(store.readTracks(target).isEmpty())
        assertNull(store.readSourceRaw(target))
        assertNull(store.getMeta(target))

        store.saveTranslation(target, "   \n\t  ", "m")
        assertTrue("纯空白译文不应产出可显示轨道", store.readTracks(target).isEmpty())
    }

    @Test
    fun setOffsetMs_persistsOffsetAndZeroOnEmptySongDoesNotLeaveDirectory() {
        val store = store()
        val target = song("file:///music/offset.flac")

        store.setOffsetMs(target, 1500L)
        assertEquals(1500L, store.getOffsetMs(target))
        assertEquals(1500L, store.getMeta(target)?.offsetMs)

        store.setOffsetMs(target, 0L)
        assertEquals(0L, store.getOffsetMs(target))
        assertNull(store.getMeta(target))

        val fresh = song("file:///music/never-saved.flac")
        store.setOffsetMs(fresh, 0L)
        assertFalse("归零且无字幕时不保留空目录", File(temporaryFolder.root, LocalSubtitleStore.DIR_NAME + "/" + store.stableKey(fresh)).exists())
        assertNull(store.getMeta(fresh))
    }

    @Test
    fun overlongRestoreNamesAndSpecialUriPathsStayBounded() {
        val store = store()
        val target = song("file:///music/日本語 曲名/Track #1 (remix) [v2]?token=abc%2Fdef")
        val key = store.stableKey(target)
        assertTrue(Regex("^[0-9a-f]{32}$").matches(key))
        val dir = File(temporaryFolder.root, LocalSubtitleStore.DIR_NAME)
        assertTrue(File(dir, key).canonicalPath.startsWith(dir.canonicalPath + File.separator))

        store.saveSource(target, "srt", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU, "ja")
        assertEquals(japaneseSrt, store.readSourceRaw(target)?.content)
        assertEquals(1, store.readTracks(target).size)
        assertEquals(setOf("$key/meta.json", "$key/source.srt"), store.allBackupFiles().map { it.first }.toSet())

        val payload = "payload".toByteArray(StandardCharsets.UTF_8)
        assertFalse(store.restoreBackupFile("$key/${"a".repeat(400)}.srt", payload))
        assertFalse(store.restoreBackupFile("${"a".repeat(400)}/source.srt", payload))
        assertFalse(store.restoreBackupFile("$key/source.${"srt".repeat(200)}", payload))
        assertEquals(1, store.stats().songCount)
    }

    @Test
    fun saveSource_normalizesDisallowedAndTraversalExtToSrt() {
        val store = store()
        val target = song("file:///music/ext_guard.flac")

        store.saveSource(target, "../../escape", japaneseSrt, LocalSubtitleStore.SOURCE_KIND_TINGWU)

        val key = store.stableKey(target)
        val songDir = File(temporaryFolder.root, "${LocalSubtitleStore.DIR_NAME}/$key")
        assertTrue(File(songDir, "source.srt").isFile)
        assertFalse(File(temporaryFolder.root, "escape").exists())
        assertEquals("srt", store.readSourceRaw(target)?.ext)
    }

    @Test
    fun stableKey_unwrapsZipArchiveWhilePreservingDistinctInnerTracks() {
        val store = store()
        val archiveV1 =
            org.oxycblt.auxio.webdav.cloud139.Cloud139Url.buildFileUrl(
                "file_id_111",
                "doujin/RJ123456.zip",
            )
        val archiveV2 =
            org.oxycblt.auxio.webdav.cloud139.Cloud139Url.buildFileUrl(
                "file_id_999",
                "doujin/RJ123456.zip",
            )
        val track1V1 = song(org.oxycblt.auxio.webdav.zip.ZipUrl.build(archiveV1, "disc1/01.flac"))
        val track1V2 = song(org.oxycblt.auxio.webdav.zip.ZipUrl.build(archiveV2, "disc1/01.flac"))
        val track2V1 = song(org.oxycblt.auxio.webdav.zip.ZipUrl.build(archiveV1, "disc1/02.flac"))

        assertEquals(
            "同一压缩包内同一曲目在 cloud139 fileId 刷新后键必须保持稳定",
            store.stableKey(track1V1),
            store.stableKey(track1V2),
        )
        org.junit.Assert.assertNotEquals(
            "同一压缩包内不同曲目严禁撞键",
            store.stableKey(track1V1),
            store.stableKey(track2V1),
        )
    }
}
